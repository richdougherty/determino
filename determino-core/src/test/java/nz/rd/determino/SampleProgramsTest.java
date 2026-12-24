package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.ExitRaces;
import examples.SmallProgram;
import java.time.Duration;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Samples of the programs that long searches before 0.3.0 ran by the thousand, a few of each kind: what they found is small and quick. */
@Tag("reproducer")
class SampleProgramsTest {
    private static SearchResult search(Scenario s, int bound, Reduction reduction) {
        return s.memoryModel(MemoryModel.SEQUENTIAL).search().bound(bound).maxRuns(5_000).reduction(reduction).run();
    }

    /** The usual search finds every outcome of an exit that one leaving nothing out finds, and only a program that hangs hangs. */
    @Test
    void anExitEndsAsItShouldWhateverElseGoesOn() {
        for (String program : ExitRaces.ALL) {
            Scenario s = Scenario.main(ExitRaces.class, program);
            Set<String> every = search(s, 1, Reduction.NONE).outcomes().keySet();
            assertEquals(every, search(s, 1, Reduction.NEEDED_DEPARTURES).outcomes().keySet(), program);
            assertTrue(every.stream().noneMatch(o -> o.contains("DEADLOCK")), program + " " + every);
        }
        for (String program : ExitRaces.HANG) {
            Set<String> every = search(Scenario.main(ExitRaces.class, program), 1, Reduction.NONE).outcomes().keySet();
            assertTrue(every.stream().allMatch(o -> o.contains("DEADLOCK")), program + " " + every);
        }
    }

    /** As a cluster's node each ends the node alone, and it starts again. */
    @Test
    void aNodesExitLeavesTheClusterGoing() {
        for (String program : ExitRaces.ALL) {
            Set<String> every = Cluster.of(ExitRaces.class)
                    .node("n", ExitRaces.class.getName(), "serve", program)
                    .explore(1, Reduction.NEEDED_DEPARTURES, h -> {
                        for (int life = 0; life < 2; life++) {
                            h.start("n");
                            h.sleep(Duration.ofSeconds(5));
                        }
                        h.emit("end");
                    })
                    .outcomes()
                    .keySet();
            assertTrue(every.stream().allMatch(o -> o.endsWith("end")), program + " " + every);
        }
    }

    /** A class of java.util.concurrent inside by itself, the rest left outside: no outcome is lost. */
    @Test
    void aClassNamedAloneLosesNoOutcome() {
        String juc = "java.util.concurrent.";
        String[][] programs = {
            {"Semaphore", "sa sr|st lc", "sa|sa sr"},
            {"CountDownLatch", "ld|la", "la pr|ld ld"},
            {"ArrayBlockingQueue", "qp qp|qt qo", "qf|qo qf"},
            {"ConcurrentHashMap", "mp mg|mm mg", "mc|mp mg"},
            {"CompletableFuture", "ft fc|fd fg", "fg|fc"},
            {"locks.ReentrantLock", "lk tlk|lk", "cw|cs lk", "tlkT|lk tlk"},
            {"locks.ReentrantReadWriteLock", "rl wl|rl", "wl|wl rl"},
            {"locks.StampedLock", "so so|sw", "sw so|sw"},
        };
        for (String[] p : programs) {
            for (int i = 1; i < p.length; i++) {
                Scenario s = Scenario.of(SmallProgram.class, "run", p[i]).treat(Treatment.UNDER_TEST, juc + p[0]);
                assertEquals(
                        new TreeSet<>(search(s, 1, Reduction.NONE).outcomes().keySet()),
                        new TreeSet<>(search(s, 1, Reduction.NEEDED_DEPARTURES).outcomes().keySet()),
                        p[0] + " " + p[i]);
            }
        }
    }
}
