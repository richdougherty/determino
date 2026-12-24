package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.LoadBufferingClasses;
import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * Load buffering offers a read the constants that the program's stores write to its field. The program's classes are
 * rewritten once and shared by every run, but which classes a run loads is the run's own: a read is offered only
 * the constants of classes this run has loaded. So a run doesn't depend on which runs came before it in the same
 * program, and a schedule replays the same in a fresh program as in one that has run before.
 */
class LoadBufferingClassesTest {
    private static final int SEEDS = 60;

    private static Scenario scenario(boolean arm) {
        Scenario s = Scenario.of(LoadBufferingClasses.class, "main");
        return s.memoryModel(arm ? MemoryModel.ARM64 : MemoryModel.JMM).loadBuffering();
    }

    /** Each seed in a program of its own, and the same seeds one after another in one program. */
    private static void sameRunsFreshOrReused(boolean arm) {
        Scenario reused = scenario(arm);
        List<Outcome> fromReused = new ArrayList<>();
        for (int seed = 0; seed < SEEDS; seed++) {
            fromReused.add(reused.run(Oracle.random(seed, 0.3)));
        }
        // The reused program has rewritten Writer by now: some run took the branch that loads it.
        assertTrue(fromReused.stream().anyMatch(o -> o.label().equals("7")), "some run wrote 7: " + fromReused);
        for (int seed = 0; seed < SEEDS; seed++) {
            Outcome fresh = scenario(arm).run(Oracle.random(seed, 0.3));
            Outcome again = reused.run(Oracle.random(seed, 0.3));
            assertEquals(fresh.label(), fromReused.get(seed).label(), "seed " + seed);
            assertEquals(fresh.schedule(), fromReused.get(seed).schedule(), "seed " + seed);
            assertEquals(fresh.label(), again.label(), "seed " + seed + " run again");
            assertEquals(fresh.schedule(), again.schedule(), "seed " + seed + " run again");
            // Each schedule replays as it ran, in a fresh program and in the reused one.
            for (Outcome o : List.of(fresh, fromReused.get(seed))) {
                Outcome replayedFresh = scenario(arm).replay(o.schedule());
                Outcome replayedReused = reused.replay(o.schedule());
                assertNotEquals(Outcome.Kind.DIVERGED, replayedFresh.kind(), "seed " + seed + ": " + replayedFresh.label());
                assertNotEquals(Outcome.Kind.DIVERGED, replayedReused.kind(), "seed " + seed + ": " + replayedReused.label());
                assertEquals(o.label(), replayedFresh.label(), "seed " + seed);
                assertEquals(o.label(), replayedReused.label(), "seed " + seed);
            }
        }
    }

    @Test
    void jmmRunsDontDependOnEarlierRuns() {
        sameRunsFreshOrReused(false);
    }

    @Test
    void armRunsDontDependOnEarlierRuns() {
        sameRunsFreshOrReused(true);
    }

    /** A read before the run has loaded Writer is offered nothing, whatever earlier runs loaded. */
    @Test
    void constantsOfAClassNotLoadedAreNotOffered() {
        Scenario reused = scenario(false);
        for (int seed = 0; seed < SEEDS; seed++) {
            reused.run(Oracle.random(seed, 0.3));
        }
        assertEquals(List.of(7), reused.sites.constants("examples.LoadBufferingClasses.x", c -> true), "Writer was rewritten");
        assertEquals(List.of(), reused.sites.constants("examples.LoadBufferingClasses.x", c -> !c.endsWith("$Writer")));
    }

    /**
     * A promised read may not take a thread past its own write of the location. {@code StampedLock} keeps its lock
     * state in one field, CAS-ing it and reading it back; a thread that read a promised value there instead of its own CAS would throw
     * {@code IllegalMonitorStateException} from correct code. A run whose promise is never kept is discarded. (Today
     * no read of {@code StampedLock.state} is offered a promise, since nothing stores a constant there plainly, so this
     * guards the shape; {@code LitmusTest}'s {@code CoWR} row checks the rule itself.)
     */
    @Test
    void aPromisedReadNeverTakesAThreadPastItsOwnWrite() {
        for (MemoryModel m : new MemoryModel[] {MemoryModel.ARM64, MemoryModel.JMM}) {
            Scenario s = ConcurrencyBugsTest.scenario(examples.juc.StampedPoint.class, "NONE", "strict").memoryModel(m).loadBuffering();
            for (int seed = 0; seed < 150; seed++) {
                Outcome o = s.run(Oracle.random(seed, 0.3));
                assertTrue(o.label().equals("ok") || o.kind() == Outcome.Kind.PRUNED, m + " seed " + seed + ": " + o.label());
            }
        }
    }

    /**
     * Many read-modify-writes come before a write that a read has taken already, each right after the one it read. The JMM and ARM64
     * keep the last few of a location's writes, one that is made among them, and number them with room between: a run
     * with more than there is room for is discarded, never wrong.
     */
    @Test
    void manyReadModifyWritesGoBeforeAWriteReadEarly() {
        for (MemoryModel m : new MemoryModel[] {MemoryModel.JMM, MemoryModel.ARM64}) {
            for (int depth : new int[] {1, 32}) {
                for (int times : new int[] {3, 100, 1500}) {
                    Scenario s = Scenario.of(examples.ManyBeforeAPromise.class, "adds", times)
                            .memoryModel(m).loadBuffering().historyDepth(depth);
                    List<String> seen = new ArrayList<>();
                    for (int seed = 0; seed < 30; seed++) {
                        Outcome o = s.run(Oracle.random(seed, 0.3));
                        if (o.kind() != Outcome.Kind.PRUNED) {
                            assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
                            assertTrue(o.label().endsWith(" 5000"), o.label());
                            seen.add(o.label());
                        }
                    }
                    if (times <= 100) {
                        assertTrue(seen.contains("5000 5000"), m + ", depth " + depth + ", " + times + " times: " + seen);
                    }
                }
            }
        }
    }
}
