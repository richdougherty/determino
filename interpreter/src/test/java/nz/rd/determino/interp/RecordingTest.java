package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import nz.rd.determino.interp.classes.ClassSource;
import nz.rd.determino.interp.sched.Recording;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Every run that a search gives for an outcome has that outcome when it is made again; a run that differs stops and says where. */
class RecordingTest {
    record Case(String program, Platform platform, String world, int bound) {}

    static List<Case> cases() {
        List<Case> all = new ArrayList<>();
        List<Platform> platforms = List.of(Platform.sequential(), Platform.hotspot(Arch.X86_64, Tier.C2), Platform.hotspot(Arch.AARCH64, Tier.C2),
                Platform.hotspot(Arch.PPC64, Tier.C2), Platform.weakest());
        for (Platform p : platforms) {
            for (String program : List.of("probe.SB", "probe.LostUpdate", "probe.MP", "probe.LB", "probe.DoubleChecked", "probe.LockCounter")) {
                all.add(new Case(program, p, "", 400));
            }
        }
        all.add(new Case("probe.Durable", Platform.sequential(), "", 400));
        all.add(new Case("probe.Durable", Platform.sequential(), "crash", 400));
        all.add(new Case("probe.ShortRead", Platform.sequential(), "", 200));
        all.add(new Case("probe.PingPong", Platform.sequential(), "timeouts", 200));
        all.add(new Case("probe.Weak", Platform.sequential(), "collect", 200));
        return all;
    }

    static Referee referee(Case c) {
        Referee r = new Referee(c.platform, new ClassSource(Path.of("target/test-classes")));
        r.world = World.parse(c.world);
        return r;
    }

    @ParameterizedTest
    @MethodSource("cases")
    void everyRunOfASearchCanBeMadeAgain(Case c) {
        Referee r = referee(c);
        Referee.Search s = r.search(c.program, c.bound);
        assertEquals(s.outcomes().keySet(), r.recordings.keySet());
        assertTrue(!s.outcomes().isEmpty());
        r.recordings.forEach((outcome, recording) -> {
            assertEquals(outcome, r.replay(c.program, recording).outcome());
            Recording read = Recording.ofLines(recording.lines());
            assertEquals(recording.lines(), read.lines());
            assertEquals(outcome, r.replay(c.program, read).outcome());
        });
    }

    @Test
    void aRunOfAnotherProgramOrCutShortStopsAndSaysWhere() {
        Referee r = referee(new Case("probe.SB", Platform.hotspot(Arch.X86_64, Tier.C2), "", 400));
        r.search("probe.SB", 400);
        Recording run = r.recordings.get("0,1");
        assertThrows(Recording.Mismatch.class, () -> r.replay("probe.LostUpdate", run));
        int n = run.taken().size();
        Recording shorter = new Recording(run.taken().subList(0, n - 1), run.places(), run.promises(), run.open());
        assertEquals(n - 1, assertThrows(Recording.Mismatch.class, () -> r.replay("probe.SB", shorter)).at);
    }

    @Test
    void aForkIsARunOfItsOwnThatCanBeMadeAgain() {
        Referee r = referee(new Case("probe.LostUpdate", Platform.sequential(), "", 400));
        Referee.Made first = r.first("probe.LostUpdate");
        java.util.Set<String> outcomes = new java.util.TreeSet<>();
        int[] options = new int[first.recording().steps() + 1];
        int[] at = new int[1];
        r.watched("probe.LostUpdate", first.recording(), (vm, could) -> options[at[0]++] = could.get().size());
        assertEquals(options.length, at[0]);
        for (int step = 0; step < options.length; step++) {
            for (int pick = 0; pick < options[step]; pick++) {
                Referee.Made fork = r.fork("probe.LostUpdate", first.recording(), step, pick);
                assertEquals(fork.run().outcome(), r.replay("probe.LostUpdate", fork.recording()).outcome());
                outcomes.add(fork.run().outcome());
            }
        }
        assertEquals(java.util.Set.of("1", "2"), outcomes);
    }
}
