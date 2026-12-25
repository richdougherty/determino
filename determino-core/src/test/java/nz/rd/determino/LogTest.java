package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/** determino's own log ({@code -Ddetermino.log=true}): how far a JVM came, and nothing of it in a run. */
class LogTest {
    /** The first runs of a JVM, where what the log itself uses for the first time could show in one; then a search. */
    static final class FirstRuns {
        public static void main(String[] args) throws InterruptedException {
            Scenario s = Scenario.of(examples.env.HostCaches.class, "currencies").edition(Edition.E2026_12_TYPICAL);
            for (int i = 0; i < 2; i++) {
                Outcome o = s.run(Oracle.usual());
                System.out.println(o.label() + " " + o.steps() + " " + o.traceHash());
            }
            if (args.length > 0) {
                Thread.sleep(Long.MAX_VALUE);
            }
            SearchResult r = Scenario.main(examples.MessagePassing.class).edition(Edition.E2026_12_TYPICAL).explore(2);
            r.outcomes().forEach((label, o) -> System.out.println(label + " " + o.schedule() + " " + o.traceHash()));
            System.out.println(r.runs() + " " + r.pruned());
        }
    }

    private static ProcessBuilder firstRuns(String log, String... args) {
        ProcessBuilder p = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-XX:+EnableDynamicAgentLoading",
                "-cp",
                System.getProperty("java.class.path"),
                FirstRuns.class.getName());
        p.command().addAll(List.of(args));
        p.environment().put("DETERMINO_LOG", log);
        return p;
    }

    @Test
    void theLogSaysHowFarTheJvmCameAndChangesNoRun() throws Exception {
        List<String> with = ChildJvm.output(firstRuns("true")).lines().toList();
        List<String> without = ChildJvm.output(firstRuns("false")).lines().toList();
        assertEquals(without, with.stream().filter(l -> !ChildJvm.isLog(l)).toList());
        assertEquals(List.of(), without.stream().filter(ChildJvm::isLog).toList());
        String all = String.join("\n", with);
        int at = 0;
        for (String part : List.of(
                ", Java " + Runtime.version().feature(),
                "s  starts",
                "s  ready",
                "s  the program is examples.env.HostCaches.currencies",
                "s  run 1 begins",
                "s  run 1 ends: FINISHED after ",
                "s  the program is examples.MessagePassing.main",
                "s  search ends: ")) {
            at = all.indexOf(part, at);
            assertTrue(at >= 0, part + " in its place in\n" + all);
        }
    }

    /** A JVM that a test started and that never ends: the failure says how far it came, and where it is. */
    @Test
    void aChildJvmThatHangsSaysHowFarItCame() {
        String said = assertThrows(AssertionError.class, () -> ChildJvm.output(firstRuns("true", "hang"), 20)).getMessage();
        assertTrue(said.contains("s  starts"), said);
        assertTrue(said.contains("LogTest$FirstRuns.main"), said);
    }
}
