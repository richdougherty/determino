package examples.junit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import nz.rd.determino.Fault;
import nz.rd.determino.junit.DeterminoSettings;
import nz.rd.determino.junit.DeterminoTest;
import nz.rd.determino.junit.ScenarioCustomizer;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;

/**
 * Test classes for {@code DeterminoExtensionTest} to run through JUnit: not run by the build itself (their names
 * don't end in Test).
 */
public final class Subjects {
    private Subjects() {}

    /** Two or three tasks on the common pool, each with a bug that a reader would try first. */
    public static final class AsyncTasks {
        private int count;

        private static void both(Runnable a, Runnable b) {
            CompletableFuture.allOf(CompletableFuture.runAsync(a), CompletableFuture.runAsync(b)).join();
        }

        @DeterminoTest
        void aCountLosesAnUpdate() {
            both(() -> count++, () -> count++);
            assertEquals(2, count);
        }

        @DeterminoTest
        void checksThenActs() {
            ConcurrentHashMap<String, Integer> stock = new ConcurrentHashMap<>(Map.of("tea", 1));
            Runnable sell = () -> {
                if (stock.get("tea") > 0) {
                    stock.merge("tea", -1, Integer::sum);
                }
            };
            both(sell, sell);
            assertEquals(0, stock.get("tea"));
        }

        @DeterminoTest
        void locksInOppositeOrder() {
            Object a = new Object();
            Object b = new Object();
            both(() -> locks(a, b), () -> locks(b, a));
        }

        private void locks(Object first, Object second) {
            synchronized (first) {
                synchronized (second) {
                    count++;
                }
            }
        }

        @DeterminoTest
        void sharesAList() {
            List<Integer> list = new ArrayList<>();
            both(() -> list.add(1), () -> list.add(2));
            assertEquals(2, list.size());
        }

        /** A race inside the JDK's own code, with nothing of the program's between its steps. */
        public static String sharesAListSteppedInside() throws InterruptedException {
            List<Integer> list = new ArrayList<>(List.of(0));
            Thread a = new Thread(() -> list.add(1));
            Thread b = new Thread(() -> list.add(2));
            a.start();
            b.start();
            a.join();
            b.join();
            return "size=" + list.size();
        }
    }

    public static final class Counters {
        int racy;
        int safe;

        private void twoThreads(Runnable work) throws InterruptedException {
            Thread a = new Thread(work);
            Thread b = new Thread(work);
            a.start();
            b.start();
            a.join();
            b.join();
        }

        @DeterminoTest
        void anAssumptionThatFails() {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "not on this machine");
        }

        @DeterminoTest(explore = 2)
        void synchronizedCounterHolds() throws InterruptedException {
            twoThreads(() -> {
                for (int i = 0; i < 2; i++) {
                    synchronized (this) {
                        safe++;
                    }
                }
            });
            assertEquals(4, safe);
        }

        @DeterminoTest(explore = 2)
        void racyCounterLosesAnUpdate() throws InterruptedException {
            twoThreads(() -> {
                for (int i = 0; i < 2; i++) {
                    racy++;
                }
            });
            assertEquals(4, racy);
        }

        /** A counter that a lock keeps right, in a hundred steps or so. */
        public static void safeCounter() throws InterruptedException {
            Counters c = new Counters();
            c.twoThreads(() -> {
                for (int i = 0; i < 20; i++) {
                    synchronized (c) {
                        c.safe++;
                    }
                }
            });
            assertEquals(40, c.safe);
        }

        /** Nothing for a random schedule to choose. */
        public static void oneThread() {
            assertEquals(4, 2 + 2);
        }

        @DeterminoTest
        void racyCounterInAPlainTest() throws InterruptedException {
            racyCounterLosesAnUpdate();
        }

        @DeterminoTest(seeds = 0)
        void racyCounterUnderTheUsualScheduleOnly() throws InterruptedException {
            racyCounterLosesAnUpdate(); // The usual schedule runs each thread to its end: nothing lost.
        }

        @DeterminoTest(seeds = 50)
        void randomSchedulesToo() throws InterruptedException {
            synchronizedCounterHolds();
        }

        @DeterminoTest(seeds = 30, pct = 2)
        void racyCounterUnderPct() throws InterruptedException {
            racyCounterLosesAnUpdate();
        }

        @DeterminoTest(explore = 2, maxRuns = 1)
        void racyCounterSearchCutShort() throws InterruptedException {
            racyCounterLosesAnUpdate(); // One run: the usual one, which loses nothing.
        }

        @DeterminoTest(explore = 1, faults = Fault.THREAD_START, faultThreads = "main")
        void threadStartMayFail() throws InterruptedException {
            synchronizedCounterHolds();
        }
    }

    /** Store buffering: under SC one of the two reads sees the other's write; on x86 neither may. */
    @DeterminoSettings(memoryModel = MemoryModel.X86_64, timeLimit = "1s")
    public static class OnX86 {
        int x;
        int y;
        int r1;
        int r2;

        void storeBuffering() throws InterruptedException {
            Thread a = new Thread(() -> {
                x = 1;
                r1 = y;
            });
            Thread b = new Thread(() -> {
                y = 1;
                r2 = x;
            });
            a.start();
            b.start();
            a.join();
            b.join();
            assertFalse(r1 == 0 && r2 == 0, "both reads saw 0");
        }

        @DeterminoTest(explore = 2)
        void storesWaitInTheirBuffers() throws InterruptedException {
            storeBuffering();
        }

        @DeterminoTest(explore = 2, memoryModel = MemoryModel.SEQUENTIAL)
        void notUnderSequentialConsistency() throws InterruptedException {
            storeBuffering();
        }

        @DeterminoTest
        void sleepsPastTheClassTimeLimit() throws InterruptedException {
            Thread.sleep(5_000);
        }

        @DeterminoTest(timeLimit = "10s")
        void sleepsWithinItsOwnTimeLimit() throws InterruptedException {
            Thread.sleep(5_000);
        }

        @DeterminoTest(timeLimit = "none")
        void sleepsWithNoTimeLimit() throws InterruptedException {
            Thread.sleep(5_000);
        }
    }

    /** Inherits {@link OnX86}'s settings. */
    public static final class OnX86Too extends OnX86 {
        @DeterminoTest(explore = 2)
        void inheritedSettings() throws InterruptedException {
            storeBuffering();
        }
    }

    /** A test written once, in an abstract class, and run by its subclasses. */
    public abstract static class StoreBuffering {
        int x;
        int y;
        int r1;
        int r2;

        @DeterminoTest(explore = 2)
        void neitherReadIsStale() throws InterruptedException {
            Thread a = new Thread(() -> {
                x = 1;
                r1 = y;
            });
            Thread b = new Thread(() -> {
                y = 1;
                r2 = x;
            });
            a.start();
            b.start();
            a.join();
            b.join();
            assertFalse(r1 == 0 && r2 == 0, "both reads saw 0");
        }
    }

    /** Runs {@link StoreBuffering}'s test on x86, where both reads may be stale. */
    @DeterminoSettings(memoryModel = MemoryModel.X86_64)
    public static final class StoreBufferingOnX86 extends StoreBuffering {}

    /** The same under sequential consistency, where they can't. */
    public static final class StoreBufferingUnderSc extends StoreBuffering {}

    /** Puts a scenario on x86, as a customizer: what an option the annotations lack would do. */
    public static final class OnX86Customizer implements ScenarioCustomizer {
        @Override
        public Scenario customize(Scenario scenario) {
            return scenario.memoryModel(MemoryModel.X86_64);
        }
    }

    /** Puts a scenario back under sequential consistency. */
    public static final class UnderScCustomizer implements ScenarioCustomizer {
        @Override
        public Scenario customize(Scenario scenario) {
            return scenario.memoryModel(MemoryModel.SEQUENTIAL);
        }
    }

    /** Ends a run at 1,000 steps: a run that never ends ends quickly (a bounded search makes a run per step). */
    public static final class ShortRuns implements ScenarioCustomizer {
        @Override
        public Scenario customize(Scenario scenario) {
            return scenario.stepLimit(1_000);
        }
    }

    /** A wait determino takes for work: it mixes its turns into a field it reads. */
    @DeterminoSettings(customizers = ShortRuns.class)
    public static class Spins {
        static volatile boolean ready;
        static int turns;

        void countingWait() throws InterruptedException {
            ready = false;
            Thread t = new Thread(() -> ready = true);
            t.start();
            while (!ready) {
                turns = turns * 31 + 1;
            }
            t.join();
        }

        @DeterminoTest(explore = 1, with = "strictStalls")
        void stalls() throws InterruptedException {
            countingWait();
        }

        /** Without strictStalls: each stalled run is finished by assuming the loop spins, and passes, saying so. */
        @DeterminoTest(explore = 1)
        void recovers() throws InterruptedException {
            countingWait();
        }

        @DeterminoTest(aggressiveSpins = "examples.junit.Subjects$Spins#*")
        void aggressiveByTheTest() throws InterruptedException {
            countingWait();
        }

        @DeterminoTest(explore = 1, spinLoops = "examples.junit.Subjects$Spins#countingWait")
        void aRuleSaysItSpins() throws InterruptedException {
            countingWait();
        }
    }

    /** Stalls fail, by the class's settings. */
    @DeterminoSettings(customizers = ShortRuns.class, with = "strictStalls")
    public static final class StrictSpins extends Spins {}

    public static final class Executors {
        private int n;

        @DeterminoTest(explore = 1, edition = "2026-12-typical", memoryModel = MemoryModel.SEQUENTIAL,
                treat = "java.util.concurrent.**=UNDER_TEST", without = "strictJdk")
        void lostUpdate() throws Exception {
            var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
            var a = pool.submit(() -> n++);
            var b = pool.submit(() -> n++);
            a.get();
            b.get();
            pool.shutdown();
            org.junit.jupiter.api.Assertions.assertEquals(2, n);
        }

        @DeterminoTest(edition = "2026-12-typical", treat = "java.util.concurrent.CountDownLatch=STATELESS")
        void latchLeftOutside() throws Exception {
            new java.util.concurrent.CountDownLatch(1).await();
        }

        /** A lost update on a pool, which one departure gives. */
        public static void lostOnAPool() throws Exception {
            int[] x = {0};
            Runnable increment = () -> {
                int v = x[0];
                x[0] = v + 1;
            };
            var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
            var a = pool.submit(increment);
            var b = pool.submit(increment);
            a.get();
            b.get();
            pool.shutdown();
            org.junit.jupiter.api.Assertions.assertEquals(2, x[0]);
        }

        @DeterminoTest(treat = "java.util.concurent.**=UNDER_TEST")
        void misspelt() {}
    }

    /**
     * Options by name, the class's and a test's own; under x86_64 with the compiler layer and load buffering (what was
     * HOTSPOT_X86). Treatment rules, the class's then the test's.
     */
    @DeterminoSettings(memoryModel = MemoryModel.X86_64, with = {"compilerReorderings", "loadBuffering", "strictJdk", "processors=4"},
            without = "loadBuffering", treat = "java.util.concurrent.*=UNDER_TEST")
    public static final class ByName {
        @DeterminoTest
        void byTheClass() {}

        @DeterminoTest(with = {"loadBuffering", "strictStalls"}, without = "strictJdk", treat = "java.util.HashMap=UNDER_TEST")
        void byTheTest() {}

        @DeterminoTest(treat = "java.util.HashMap=SAFE")
        void misspeltTreatment() {}

        @DeterminoTest(with = "loadBufering")
        void misspelt() {}

        @DeterminoTest(without = "processors")
        void valued() {}
    }

    /** Edition by the class, and by a test over them. */
    @DeterminoSettings(memoryModel = MemoryModel.ARM64, edition = "2026-12-typical", without = "loadBuffering")
    public static final class ByProfile {
        @DeterminoTest
        void byTheClass() {}

        @DeterminoTest(edition = "2026-12-minimal")
        void byTheTest() {}

        @DeterminoTest(edition = "2026-12-most")
        void unknownEdition() {}
    }

    /** No edition: the build's. */
    @DeterminoSettings(memoryModel = MemoryModel.X86_64)
    public static final class NoProfile {
        @DeterminoTest
        void byTheBuild() {}

        @DeterminoTest(edition = "2026-12-minimal")
        void byTheTest() {}
    }

    /** The same rule on the class. */
    @DeterminoSettings(customizers = ShortRuns.class, spinLoops = "examples.junit.Subjects$Spins#*")
    public static final class SpinsByTheClass extends Spins {}

    /** {@link StoreBuffering} on x86 by the class's customizer. */
    @DeterminoSettings(customizers = OnX86Customizer.class)
    public static final class StoreBufferingCustomized extends StoreBuffering {
        @DeterminoTest(explore = 2, customizers = UnderScCustomizer.class)
        void underScByTheTestsOwn() throws InterruptedException {
            neitherReadIsStale(); // The test's customizer goes after the class's.
        }
    }

    /** Assertions on threads of the test's own: a JVM prints what kills such a thread, and the test goes on. */
    public static final class Workers {
        private static void onAThread(String name, Runnable work, Thread.UncaughtExceptionHandler handler) throws InterruptedException {
            Thread t = new Thread(work, name);
            if (handler != null) {
                t.setUncaughtExceptionHandler(handler);
            }
            t.start();
            t.join();
        }

        @DeterminoTest
        void anAssertionThatFailsOnAWorker() throws InterruptedException {
            onAThread("checker", () -> assertEquals(1, 2, "on the worker"), null);
        }

        @DeterminoTest
        void anExceptionTheProgramsHandlerTakes() throws InterruptedException {
            onAThread("handled", () -> {
                throw new IllegalStateException("expected");
            }, (t, e) -> {});
        }
    }

    /** Shapes the sandbox can't run as written. */
    public static class Unsupported {
        @DeterminoTest(faultProbability = 0.5)
        void faultProbabilityWithoutFaults() {}

        @DeterminoTest
        void printsALot() {
            for (int i = 1; i <= 25; i++) {
                System.out.println("line " + i);
            }
            throw new IllegalStateException("after printing");
        }

        @Nested
        public class Inner {
            @DeterminoTest
            void inAnInnerClass() {}
        }
    }

    /** An abstract class's test, which only a subclass can run. */
    public abstract static class Abstract {
        @DeterminoTest
        void inAnAbstractClass() {}
    }

    public static class WithBeforeEach {
        int ready;

        @BeforeEach
        void setUp() {
            ready = 1;
        }

        @DeterminoTest
        void usesTheSetUp() {
            assertEquals(1, ready);
        }
    }

    public static class WithBeforeAll {
        @BeforeAll
        static void setUpOnce() {}
    }

    /** Inherits a lifecycle method. */
    public static final class InheritsBeforeAll extends WithBeforeAll {
        @DeterminoTest
        void test() {}
    }

    /** Settings of a test that go for nothing, or run it elsewhere. */
    public static final class Mistaken {
        @DeterminoTest(maxRuns = 5)
        void maxRunsOfNoSearch() {}

        @DeterminoTest(explore = -4)
        void negativeBound() {}

        @DeterminoTest(pct = 3, seeds = 0)
        void pctOfNoSeeds() {}

        @DeterminoTest
        @org.junit.jupiter.api.RepeatedTest(2)
        void repeated() {}
    }

    /** What a search's run and its replay can differ in: a run of more steps than a replay lets time stand still for. */
    public static final class Late {
        static volatile int x;

        @DeterminoTest(explore = 0, edition = "2026-12-typical", memoryModel = MemoryModel.X86_64)
        void timeStoodStill() {
            Thread sleeper = new Thread(() -> {
                try {
                    Thread.sleep(10_000);
                } catch (InterruptedException e) {
                    // Ends.
                }
            });
            sleeper.setDaemon(true);
            sleeper.start();
            Thread.yield();
            long start = System.nanoTime();
            for (int i = 0; i < 3_000; i++) {
                x = i;
            }
            if (System.nanoTime() - start < 1_000_000) {
                throw new IllegalStateException("too fast");
            }
        }
    }

    /** Two reads that may each see the write after the other: load buffering promises some of those writes in vain. */
    public static final class LoadBuffering {
        static int x, y;

        void run() throws InterruptedException {
            Thread t = new Thread(() -> {
                int r = y;
                x = 1;
            });
            t.start();
            int r = x;
            y = 1;
            t.join();
        }
    }

    /** One order fails an assumption, and another the test. */
    public static final class AssumesAndFails {
        static volatile int x;

        @DeterminoTest(explore = 1)
        void either() throws InterruptedException {
            Thread t = new Thread(() -> x = 1);
            t.start();
            int r = x;
            t.join();
            org.junit.jupiter.api.Assumptions.assumeTrue(r == 1, "not this order");
            throw new IllegalStateException("the failure");
        }
    }

    /** Settings to add to. */
    @DeterminoSettings(edition = "2026-12-minimal", memoryModel = MemoryModel.JMM, with = "strictStalls", timeLimit = "7s")
    public static class SettingsAbove {
        @DeterminoTest
        void inherited() {}
    }

    /** Its own model in place of its superclass's; the rest over it. */
    @DeterminoSettings(memoryModel = MemoryModel.ARM64, with = "hoistedReads", without = "spinHeuristic")
    public static class SettingsBelow extends SettingsAbove {}
}
