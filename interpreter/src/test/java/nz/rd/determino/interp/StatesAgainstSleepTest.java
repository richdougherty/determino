package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Two ways for a search to leave runs out, held against each other: sleep sets (steps that commute) and states seen
 * (vm.SeenStates). Where both searches end, they must give the same outcomes. Where one stops at its bound, what it
 * found must be among the other's. The table of runs and times goes to target/states-table.md.
 */
/** Long (about 50 minutes at the default bound): run with -Dstates.test=true. */
@org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "states.test", matches = "true")
@Tag("slow")
class StatesAgainstSleepTest {
    private static final Platform X86 = new Platform(Platform.Arch.X86_64, Platform.Vm.HOTSPOT, Platform.Tier.C2, 21, Platform.Os.LINUX);
    private static final Platform ARM = new Platform(Platform.Arch.AARCH64, Platform.Vm.HOTSPOT, Platform.Tier.C2, 21, Platform.Os.LINUX);
    private static final int BOUND = Integer.getInteger("states.bound", 15_000);

    private static final String[] EVERYWHERE = {
        "probe.SB", "probe.MP", "probe.LB", "probe.LBData", "probe.SBVolatile", "probe.MPVolatile", "probe.LBVolatile", "probe.AddrMP",
        "probe.GuardedPublish", "probe.mark.Publish", "probe.CasCounter", "probe.LostUpdate", "probe.LockCounter", "probe.DoubleChecked",
        "probe.ComputeOnce", "probe.Durable", "probe.DurableSynced", "probe.ShortRead", "probe.Callbacks#task",
    };

    @Test
    void sameOutcomes() throws Exception {
        List<String> table = new ArrayList<>(List.of(
                "| program | platform | sleep sets: runs | ms | states seen: runs | ms | states | digests | ms per digest | outcomes |",
                "|---|---|---|---|---|---|---|---|---|---|"));
        List<String> different = new ArrayList<>();
        String only = System.getProperty("states.only");
        for (Platform p : new Platform[] {Platform.sequential(), X86, ARM}) {
            List<String> programs = new ArrayList<>(List.of(EVERYWHERE));
            if (p != ARM) {
                programs.add("probe.IRIW");
            }
            for (String program : programs) {
                if (only != null && !program.contains(only)) {
                    continue;
                }
                Referee bySleep = new Referee(p, PlainTest.SOURCE);
                bySleep.states = false;
                long t0 = System.currentTimeMillis();
                Referee.Search a = bySleep.search(program, BOUND);
                long t1 = System.currentTimeMillis();
                Referee byStates = new Referee(p, PlainTest.SOURCE);
                byStates.states = true;
                Referee.Search b = byStates.search(program, BOUND);
                long t2 = System.currentTimeMillis();
                String row = "| " + program.substring(6) + " | " + p.arch() + " | " + runs(a) + " | " + (t1 - t0) + " | " + runs(b) + " | " + (t2 - t1) + " | "
                        + byStates.statesSeen + " | " + byStates.digests + " | " + String.format("%.2f", byStates.digestNanos / 1e6 / Math.max(1, byStates.digests))
                        + " | " + b.outcomes().keySet() + (a.outcomes().keySet().equals(b.outcomes().keySet()) ? "" : " **sleep sets: " + a.outcomes().keySet() + "**") + " |";
                System.out.println(row);
                table.add(row);
                boolean same = a.exhaustive() && b.exhaustive() ? a.outcomes().keySet().equals(b.outcomes().keySet())
                        : a.exhaustive() ? a.outcomes().keySet().containsAll(b.outcomes().keySet())
                        : !b.exhaustive() || b.outcomes().keySet().containsAll(a.outcomes().keySet());
                if (!same) {
                    different.add(program + " on " + p.arch() + ": sleep sets " + a + ", states " + b);
                }
            }
        }
        Files.createDirectories(Path.of("target"));
        Files.write(Path.of("target/states-table" + (only == null ? "" : "-" + only) + ".md"), table);
        assertEquals(List.of(), different);
    }

    private static String runs(Referee.Search s) {
        return s.exhaustive() ? Integer.toString(s.runs()) : "not ended at " + s.runs();
    }
}
