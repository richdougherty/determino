package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.interp.Ending;
import nz.rd.determino.interp.Platform;
import nz.rd.determino.interp.Referee;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Threads that go round and round while each could step: told only where a run came back to a state it was in, and nothing tried ended it. */
@Tag("slow")
class GoesRoundTest {
    static volatile boolean open, ready;
    static volatile int late;

    /** Ann and Bob each wait, awake, for a flag that is set only if the setter comes before the writer. */
    static String twoWaitAwake() throws InterruptedException {
        open = ready = false;
        late = 0;
        Thread ann = new Thread(() -> { while (!open) { } }, "Ann");
        Thread bob = new Thread(() -> { while (!ready) { } }, "Bob");
        Thread setter = new Thread(() -> { if (late == 0) { open = true; ready = true; } }, "setter");
        ann.start();
        bob.start();
        setter.start();
        late = 1;
        ann.join();
        bob.join();
        return "ended";
    }

    @Test
    void theStepsThatRepeatAreTold() {
        Search s = Determino.search(GoesRoundTest::twoWaitAwake, 20_000);
        assertEquals(Set.of("ended", Referee.GOES_ROUND), s.outcomes(), s.toString());
        String e = assertThrows(AssertionError.class, () -> s.assertNever(Ending.SPINS)).getMessage();
        String round = e.substring(e.indexOf("From here the threads can go round for ever"), e.indexOf("\n\n-> "));
        assertEquals(2, round.lines().filter(l -> l.matches(" *\\d+  .*")).count(), round);
        assertTrue(round.contains("Ann reads GoesRoundTest.open = 0") && round.contains("Bob reads GoesRoundTest.ready = 0"), round);
    }

    @Test
    void itIsMadeAgainAndKeptAsText() {
        Run run = Determino.search(GoesRoundTest::twoWaitAwake, 20_000).run(Referee.GOES_ROUND);
        assertEquals(Ending.SPINS, run.ending());
        Run again = Determino.again(GoesRoundTest::twoWaitAwake, run.line());
        assertEquals(Ending.SPINS, again.ending());
        assertEquals(run.told(), again.told());
    }

    static String oneWaitsAwake() throws InterruptedException {
        open = false;
        late = 0;
        Thread setter = new Thread(() -> { if (late == 0) { open = true; } }, "setter");
        setter.start();
        late = 1;
        while (!open) { }
        return "ended";
    }

    @Test
    void withOneThreadLeftToo() {
        Search s = Determino.search(GoesRoundTest::oneWaitsAwake, 20_000);
        assertEquals(Set.of("ended", Referee.GOES_ROUND), s.outcomes(), s.toString());
        assertTrue(s.run(Referee.GOES_ROUND).steps() < 100);
    }

    static String someoneEndsIt() throws InterruptedException {
        open = false;
        Thread setter = new Thread(() -> open = true, "setter");
        setter.start();
        while (!open) { }
        return "ended";
    }

    /** Going round here only takes a scheduler that never lets the setter go: not told. */
    @Test
    void aWaitThatSomeoneEndsIsNotTold() {
        assertEquals(Set.of("ended"), Determino.search(GoesRoundTest::someoneEndsIt, 20_000).outcomes());
    }

    static int x, y;

    static String noLoop() throws InterruptedException {
        x = y = 0;
        int[] r = new int[2];
        Thread ann = new Thread(() -> { x = 1; r[0] = y; }, "Ann");
        ann.start();
        y = 1;
        r[1] = x;
        ann.join();
        return r[0] + "," + r[1];
    }

    /** A processor's wrong guess is no run; that no run ended after it doesn't make it a loop. */
    @Test
    void aProgramWithoutALoopNeverGoesRound() {
        for (Platform p : new Platform[] {Platform.hotspot(Platform.Arch.X86_64, Platform.Tier.C2), Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2)}) {
            Search s = Determino.on(p).search(GoesRoundTest::noLoop, 20_000);
            assertFalse(s.outcomes().contains(Referee.GOES_ROUND), p + "\n" + s);
        }
    }

    static volatile boolean annWants, bobWants;

    static String tooPolite() throws InterruptedException {
        annWants = bobWants = false;
        Thread ann = new Thread(() -> {
            boolean free = false;
            while (!free) {
                annWants = true;
                free = !bobWants;
                annWants = false;
            }
        }, "Ann");
        ann.start();
        boolean free = false;
        while (!free) {
            bobWants = true;
            free = !annWants;
            bobWants = false;
        }
        ann.join();
        return "ended";
    }

    /**
     * A gap, known: these two can give way to each other for ever, but another order always ends it, so it is not told. The search
     * itself ends, since a loop that writes comes back to a state it had.
     */
    @Test
    void twoThatCouldStillEndAreNotTold() {
        Search s = Determino.search(GoesRoundTest::tooPolite, 3_000);
        assertEquals(Set.of("ended"), s.outcomes());
        assertTrue(s.finished(), s.toString());
    }
}
