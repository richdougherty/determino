package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import examples.AtomicPublish;
import examples.ClassInitPublish;
import examples.Deadlock;
import examples.DoubleCheckedLocking;
import examples.HelloSleep;
import examples.HelloWorld;
import examples.HelloWorldThreads;
import examples.MessagePassing;
import examples.PingPong;
import examples.RacyCounter;
import examples.StoreBuffering;
import examples.SyncCounter;
import examples.VolatileDoubleCheckedLocking;
import examples.VolatileMessagePassing;
import examples.VolatileStoreBuffering;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * The small steps from "hello world" to control over concurrent programs: output, virtual time, schedules that
 * replay, monitors, wait and notify, deadlocks, and what the memory model lets a racy program see. Random runs are
 * under the JMM's letter ({@link MemoryModel#JMM}); searches are under {@link Edition#E2026_12_MINIMAL}, so their outcome sets
 * are the bare memory models' (2026-12-typical's compiler layer adds more).
 */
class GettingStartedTest {
    private static Scenario main(Class<?> c) {
        return Scenario.main(c);
    }

    private static Outcome run(Class<?> c, long seed) {
        return main(c).memoryModel(MemoryModel.JMM).run(Oracle.random(seed, 0.3));
    }

    private static Outcome finished(Outcome o) {
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        return o;
    }

    @Test
    void helloWorldPrintsItsTwoLines() {
        Outcome o = finished(run(HelloWorld.class, 0));
        assertEquals(java.util.List.of("Hello, world!", "Goodbye, world!"), o.output());
    }

    @Test
    void aSleepTakesVirtualTimeNotRealTime() {
        long realStart = System.nanoTime();
        Outcome o = finished(run(HelloSleep.class, 0));
        assertEquals("Hello, world! (1000ms later)", o.label());
        assertEquals(1_000_000_000L, o.virtualNanos());
        assertTrue(System.nanoTime() - realStart < 1_000_000_000L, "virtual time: no real sleeping");
    }

    @Test
    void twoThreadsPrintInEitherOrderAndEachSeedReplays() {
        Set<String> outputs = new TreeSet<>();
        for (long seed = 0; seed < 20; seed++) {
            Outcome o = finished(run(HelloWorldThreads.class, seed));
            assertEquals(o.label(), run(HelloWorldThreads.class, seed).label());
            assertEquals(o.schedule(), run(HelloWorldThreads.class, seed).schedule());
            outputs.add(o.label());
        }
        assertEquals(Set.of("hello world", "world hello"), outputs);
    }

    @Test
    void aScheduleCanBeReplayed() {
        Outcome original = run(HelloWorldThreads.class, 7);
        assertEquals(original.label(), main(HelloWorldThreads.class).memoryModel(MemoryModel.JMM).replay(original.schedule()).label());
    }

    @Test
    void monitorsMakeACounterSafe() {
        for (long seed = 0; seed < 10; seed++) {
            assertEquals("2000 2000", finished(run(SyncCounter.class, seed)).label());
        }
    }

    @Test
    void withoutMonitorsUpdatesAreLost() {
        Set<String> outputs = new TreeSet<>();
        for (long seed = 0; seed < 10; seed++) {
            outputs.add(finished(run(RacyCounter.class, seed)).label());
        }
        assertTrue(outputs.stream().anyMatch(s -> Integer.parseInt(s) < 200), "expected a lost update in " + outputs);
    }

    @Test
    void waitAndNotifyTakeTurns() {
        for (long seed = 0; seed < 10; seed++) {
            Outcome o = run(PingPong.class, seed);
            if (o.kind() == Outcome.Kind.PRUNED) {
                continue; // A discarded run (a promise load buffering made and no thread kept): not an outcome, as in LibRuns.
            }
            assertEquals("ping pong ping pong ping pong", finished(o).label());
        }
    }

    @Test
    void deadlocksAreDetectedAndExplained() {
        Outcome o = run(Deadlock.class, 0);
        assertEquals(Outcome.Kind.DEADLOCK, o.kind(), o.label());
        assertTrue(o.output().isEmpty(), o.label());
        // The detail names each blocked thread and what it waits for.
        assertTrue(o.detail().contains("first") && o.detail().contains("second") && o.detail().contains("main"), o.detail());
        Outcome usual = fast(Deadlock.class).run(Oracle.usual());
        assertEquals(Outcome.Kind.DEADLOCK, usual.kind());
        assertTrue(usual.detail().contains("first waits to lock") && usual.detail().contains("second waits to lock"), usual.detail());
    }

    private static Set<String> outcomes(Class<?> c, int seeds) {
        Set<String> outputs = new TreeSet<>();
        for (long seed = 0; seed < seeds; seed++) {
            Outcome o = run(c, seed);
            if (o.kind() == Outcome.Kind.PRUNED) {
                continue; // A discarded run (a promise load buffering made and no thread kept): not an outcome, as in LibRuns.
            }
            outputs.add(finished(o).label());
        }
        return outputs;
    }

    @Test
    void withoutVolatileAFlagDoesNotPublishData() {
        assertEquals(Set.of("0", "42"), outcomes(MessagePassing.class, 40));
        assertEquals(Set.of("42"), outcomes(VolatileMessagePassing.class, 40));
    }

    @Test
    void withoutVolatileStoresCanBeReordered() {
        assertTrue(outcomes(StoreBuffering.class, 40).contains("0 0"));
        assertFalse(outcomes(VolatileStoreBuffering.class, 40).contains("0 0"));
    }

    @Test
    void brokenDoubleCheckedLockingIsCaught() {
        Set<String> broken = outcomes(DoubleCheckedLocking.class, 60);
        assertTrue(broken.stream().anyMatch(s -> s.contains("0")), "expected a half-constructed Helper in " + broken);
        assertEquals(Set.of("42 42"), outcomes(VolatileDoubleCheckedLocking.class, 60));
    }

    @Test
    void correctPublicationIsNeverReportedAsABug() {
        assertEquals(Set.of("42"), outcomes(AtomicPublish.class, 40));
        assertEquals(Set.of("8080 8080"), outcomes(ClassInitPublish.class, 40));
        assertEquals(Set.of("2000 2000"), outcomes(SyncCounter.class, 10));
    }

    @Test
    void staleReadsAreReplayable() {
        for (long seed = 0; seed < 40; seed++) {
            Outcome o = run(MessagePassing.class, seed);
            if (o.label().equals("0")) {
                assertEquals("0", main(MessagePassing.class).memoryModel(MemoryModel.JMM).replay(o.schedule()).label());
                return;
            }
        }
        fail("no stale read found");
    }

    /** Under 2026-12-minimal, for searches: the outcome sets are the bare memory models'. */
    private static Scenario fast(Class<?> c) {
        return Scenario.of(c, "main", (Object) new String[0]).edition(Edition.E2026_12_MINIMAL);
    }

    private static Set<String> within(Scenario s, int bound) {
        return new TreeSet<>(s.explore(bound, Reduction.NEEDED_DEPARTURES).outcomes().keySet());
    }

    @Test
    void storeBufferingGivesZeroZeroOnlyUnderTso() {
        Set<String> sc = within(fast(examples.StoreBuffering.class), 3);
        Set<String> tso = within(fast(examples.StoreBuffering.class).memoryModel(MemoryModel.X86_64), 3);
        assertEquals(Set.of("0 1", "1 0", "1 1"), sc);
        assertEquals(Set.of("0 0", "0 1", "1 0", "1 1"), tso);
        // A volatile store drains the buffer: no "0 0".
        assertEquals(Set.of("0 1", "1 0", "1 1"), within(fast(examples.VolatileStoreBuffering.class).memoryModel(MemoryModel.X86_64), 3));
    }

    @Test
    void aLostUpdateIsFoundReplayedAndExplained() {
        Scenario counter = fast(examples.RacyCounter.class);
        assertEquals("200", counter.run(Oracle.usual()).label());
        SearchResult r = counter.explore(2, Reduction.NEEDED_DEPARTURES, 2_000);
        String lost = r.outcomes().keySet().stream().filter(o -> !o.equals("200")).findFirst().orElseThrow();
        assertTrue(Integer.parseInt(lost) < 200, lost);
        assertEquals(lost, counter.replay(r.schedules().get(lost)).label());
        // The schedule says where, in the program's own terms.
        assertTrue(r.schedules().get(lost).toString().contains("RacyCounter.count at RacyCounter.lambda$main$0:"), r.schedules().get(lost).toString());
    }

    @Test
    void monitorsExcludeAndWaitAndNotifyWork() {
        Scenario sync = fast(examples.SyncCounter.class);
        for (int seed = 0; seed < 10; seed++) {
            assertEquals("2000 2000", sync.run(Oracle.random(seed, 0.3)).label());
        }
        assertEquals(Set.of("ping pong ping pong ping pong"), within(fast(examples.PingPong.class), 2));
    }

    @Test
    void messagePassingIsSafeOnX86AndASpinnerDoesNotStarveItsWriter() {
        assertEquals("42", fast(examples.MessagePassing.class).run(Oracle.usual()).label());
        for (int seed = 0; seed < 20; seed++) {
            assertEquals("42", fast(examples.MessagePassing.class).memoryModel(MemoryModel.X86_64).run(Oracle.random(seed, 0.3)).label());
        }
    }

    @Test
    void aSpinLoopCanBeSearched() {
        // The reader spins on a flag. A spin hint is a step after which the thread stands aside until someone else
        // has stepped, so a search (which runs without fairness) is of a handful of runs, not of a million spins.
        SearchResult sc = fast(examples.MessagePassing.class).explore(2, Reduction.NEEDED_DEPARTURES, 500);
        assertTrue(sc.complete() && sc.runs() < 100, sc.runs() + " runs");
        assertEquals(Set.of("42"), sc.outcomes().keySet());
        assertEquals(Set.of("42"), within(fast(examples.MessagePassing.class).memoryModel(MemoryModel.X86_64), 2));
        // Under the JMM's letter the reader may see the flag and not the data.
        assertEquals(Set.of("42", "0"), within(fast(examples.MessagePassing.class).memoryModel(MemoryModel.JMM), 2));
    }

    @Test
    void aLoopWithNoSpinHintCanBeSearched() {
        // while (!ready) {}: a read, a jump back, a read. The second time round the loop has only looked at what it
        // looked at before, and its back-edge is a pause, as if it had said Thread.onSpinWait().
        SearchResult sc = fast(examples.spin.SpinNoHint.class).explore(2, Reduction.NEEDED_DEPARTURES, 500);
        assertTrue(sc.complete() && sc.runs() < 100, sc.runs() + " runs");
        assertEquals(Set.of("42"), sc.outcomes().keySet());
        assertEquals(Set.of("42"), within(fast(examples.spin.SpinNoHint.class).memoryModel(MemoryModel.X86_64), 2));
        assertEquals(Set.of("42", "0"), within(fast(examples.spin.SpinNoHint.class).memoryModel(MemoryModel.JMM), 2));
        assertEquals("42", fast(examples.spin.SpinNoHint.class).run(Oracle.usual()).label());
        // A spin lock: the compare-and-set that fails changed nothing, so a loop of them is a loop that only looks.
        SearchResult lock = fast(examples.spin.SpinLock.class).explore(2, Reduction.NEEDED_DEPARTURES, 20_000);
        assertTrue(lock.complete(), lock.runs() + " runs");
        assertEquals(Set.of("4"), lock.outcomes().keySet());
        for (int seed = 0; seed < 20; seed++) {
            assertEquals("4", fast(examples.spin.SpinLock.class).memoryModel(MemoryModel.X86_64).run(Oracle.random(seed, 0.3)).label());
        }
    }

    @Test
    void aProgramIsRewrittenOnceForAllItsRuns() {
        Scenario s = fast(examples.SyncCounter.class);
        s.run(Oracle.usual());
        int sites = s.sites.size();
        assertTrue(sites > 0);
        for (int i = 0; i < 5; i++) {
            assertEquals("2000 2000", s.memoryModel(MemoryModel.X86_64).run(Oracle.usual()).label());
        }
        assertEquals(sites, s.sites.size()); // No class was rewritten again: statics are fresh because the classes are.
    }
}
