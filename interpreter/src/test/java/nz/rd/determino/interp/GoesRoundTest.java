package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A thread that goes round on a read nobody has raced with yet: the place looks quiet, so the reader never gives way
 * and the writer never comes to its turn. The search must not take "the first run was cut" for the whole answer
 */
class GoesRoundTest {
    @Test
    void theWriterGetsItsTurn() {
        for (boolean states : new boolean[] {false, true}) {
            for (Platform p : new Platform[] {Platform.sequential(), Platform.hotspot(Arch.X86_64, Tier.C2), Platform.hotspot(Arch.AARCH64, Tier.C2)}) {
                Referee referee = new Referee(p, PlainTest.SOURCE);
                referee.states = states;
                referee.compile = "never";
                referee.predictions = 0; // with branches predicted on loads not finished, AArch64 did not end within 4 minutes
                // Without states seen a run may choose the reader again and again: there the turns are bounded, and the
                // test asks only that the outcome is found, not that the search ends.
                referee.maxTurns = states ? Long.MAX_VALUE : 60;
                Referee.Search s = referee.search("probe.SpinRead", states ? 20_000 : 150);
                System.out.println("SpinRead on " + p + (states ? " states: " : ": ") + s.runs() + " runs, " + s.outcomes().keySet());
                assertEquals(true, s.outcomes().containsKey("seen"), "on " + p + ": " + s.outcomes().keySet());
            }
        }
    }

    /**
     * The same reader counting its turns in a field of its own: at the cut it may have read nothing since its last
     * write, and the flag stayed quiet (the library's side found the hole in "read since its last write").
     */
    @Test
    void theWriterGetsItsTurnThoughTheReaderCounts() {
        for (Platform p : new Platform[] {Platform.sequential(), Platform.hotspot(Arch.X86_64, Tier.C2)}) {
            Referee referee = new Referee(p, PlainTest.SOURCE);
            referee.compile = "never";
            referee.predictions = 0;
            referee.maxTurns = 60;
            Referee.Search s = referee.search("probe.SpinCount", 150);
            System.out.println("SpinCount on " + p + ": " + s.runs() + " runs, " + s.outcomes().keySet());
            assertEquals(true, s.outcomes().containsKey("seen"), "on " + p + ": " + s.outcomes().keySet());
            // With "read since its last write" the flag stayed quiet in the run that was cut, and that run, the reader
            // alone for all the machine's steps, was given as an outcome beside the runs cut at 60 turns.
            assertEquals(1, s.outcomes().keySet().stream().filter(o -> o.startsWith("cut")).count(), "on " + p + ": " + s.outcomes().keySet());
        }
    }

    /**
     * Two threads that go round for ever while each could step: no run ends there and none is "stuck", so a search by
     * states dropped every such run and said only "ended". It now says that the program can
     * come to where no order of steps ends; and it does not say so of SpinRead, where another order always ends.
     */
    @Tag("slow")
    @Test
    void aStateNoScheduleLeavesIsAnOutcome() {
        for (Platform p : new Platform[] {Platform.sequential(), Platform.hotspot(Arch.X86_64, Tier.C2)}) {
            Referee referee = new Referee(p, PlainTest.SOURCE);
            referee.states = true;
            referee.compile = "never";
            referee.predictions = 0;
            Referee.Search s = referee.search("probe.MaySpin", 50_000);
            System.out.println("MaySpin on " + p + " states: " + s.runs() + " runs, " + s.outcomes().keySet());
            assertEquals(true, s.exhaustive(), "the search reached its bound");
            assertEquals(java.util.Set.of("ended", Referee.GOES_ROUND), s.outcomes().keySet(), "on " + p);
            assertEquals(Ending.SPINS, referee.endings.get(Referee.GOES_ROUND));
            Referee.Search spin = referee.search("probe.SpinRead", 20_000);
            assertEquals(java.util.Set.of("seen"), spin.outcomes().keySet(), "another order ends: on " + p);
        }
    }

    /**
     * A processor's wrong guess of a branch is dropped as no run; states after it lead to no end, and the search once
     * took them for a place the program never leaves. The program is one that SmallProgram makes: no loop.
     */
    @Test
    void aWrongGuessIsNoCircle(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws java.io.IOException {
        new SmallProgram(true, 2, 0, new int[] {0, 0}, java.util.List.of(
                java.util.List.of(SmallProgram.read(0), SmallProgram.ifRead(1), SmallProgram.read(1)),
                java.util.List.of(SmallProgram.write(1, 1), SmallProgram.write(0, 1)))).write(dir, "Guess");
        Referee referee = new Referee(Platform.hotspot(Arch.AARCH64, Tier.C2), new nz.rd.determino.interp.classes.ClassSource(dir));
        referee.states = true;
        Referee.Search s = referee.search("Guess", 50_000);
        System.out.println("Guess by states: " + s);
        assertEquals(true, s.exhaustive(), "the search reached its bound");
        assertEquals(false, s.outcomes().containsKey(Referee.GOES_ROUND), "it has no loop: " + s.outcomes().keySet());
    }

    /**
     * A loop that writes on every turn comes back to a state it was in, so a search by states of it ends. It did not
     * while the search's clocks were told as numbers, which grow with each write (20,000 runs, the bound). From every
     * state some order ends, so it is not told as having no end.
     */
    @Test
    void aLoopThatWritesComesBackToAState() {
        for (Platform p : new Platform[] {Platform.sequential(), Platform.hotspot(Arch.X86_64, Tier.C2)}) {
            Referee referee = new Referee(p, PlainTest.SOURCE);
            referee.states = true;
            Referee.Search s = referee.search("probe.Polite", 20_000);
            System.out.println("Polite by states on " + p + ": " + s);
            assertEquals(true, s.exhaustive(), "the search reached its bound on " + p);
            assertEquals(java.util.Set.of("ended"), s.outcomes().keySet(), "on " + p);
        }
    }
}
