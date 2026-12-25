package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import nz.rd.determino.interp.Ending;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** A search ends when it was told to, and says what it left undone. */
class BoundTest {
    static String throughAQueue() throws InterruptedException {
        ArrayBlockingQueue<Integer> q = new ArrayBlockingQueue<>(1);
        Thread producer = new Thread(() -> {
            try {
                for (int i = 0; i < 3; i++) {
                    q.put(i);
                }
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }, "producer");
        producer.start();
        String all = "" + q.take() + q.take() + q.take();
        producer.join();
        return all;
    }

    /**
     * The JDK's Condition.await goes round while the thread that signals is between two writes. The search went on with orders in
     * which that thread never came to its turn: 300 runs weren't over after nine minutes.
     */
    @Test
    void aThreadThatGoesRoundWaitingDoesNotHoldUpTheSearch() {
        Search s = Determino.search(BoundTest::throughAQueue, 60);
        assertEquals(Set.of("012"), s.outcomes());
        assertTrue(s.runs() <= 60, s.toString());
        assertFalse(s.finished());
        assertTrue(s.toString().contains("(depth first, with random orders between) stopped at its bound, after 60 runs, 30 of them in random orders") && s.toString().contains("each time at a new place where threads meet"), s.toString());
    }

    static int counted;

    static int twoTasksCount() throws InterruptedException {
        counted = 0;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        pool.submit(() -> counted++);
        pool.submit(() -> counted++);
        pool.shutdown();
        assertTrue(pool.awaitTermination(1, TimeUnit.HOURS));
        return counted;
    }

    /** The search began again 45 times, once for nearly every class it met something at, and none of the 1,000 runs was left to find it. */
    @Test
    void aLostUpdateInAPoolIsFoundWithinTheUsualBound() {
        assertEquals(Set.of("1", "2"), Determino.search(BoundTest::twoTasksCount).outcomes());
    }

    @Test
    void aBoundInTime() {
        Search s = Determino.on(Platform.sequential()).search(BoundTest::throughAQueue, 1_000_000, Duration.ofMillis(300));
        assertFalse(s.finished());
        assertTrue(s.toString().contains(" and PT0.3S"), s.toString());
    }

    @Test
    void aBoundTooLowForAnyRunIsNoSuccess() {
        Search s = Determino.search(BoundTest::throughAQueue, 1);
        assertThrows(AssertionError.class, () -> s.assertAlwaysWithinBound(o -> true));
        assertThrows(AssertionError.class, () -> s.assertNeverWithinBound(Ending.STUCK));
    }

    static volatile boolean go;

    static String goesRound() throws InterruptedException {
        Thread other = new Thread(() -> go = true, "other");
        other.start();
        while (!go) {}
        other.join();
        return "went on";
    }

    static int left, right;

    static String oneEach() throws InterruptedException {
        left = right = 0;
        Thread other = new Thread(() -> right = left + 1, "other");
        other.start();
        left = right + 1;
        other.join();
        return left + "," + right;
    }

    /** Only the search that skips nothing says that every order was tried; the others name what they skipped. */
    static String waitsAndCounts() throws InterruptedException {
        go = false;
        Thread other = new Thread(() -> go = true, "other");
        other.start();
        for (long turns = 0; !go; turns++) { // never twice in the same state
            Thread.onSpinWait();
        }
        other.join();
        return "went on";
    }

    static String waitsAtWork() throws InterruptedException {
        go = false;
        Thread other = new Thread(() -> go = true, "other");
        other.start();
        for (long turns = 0; !go; turns++) {}
        other.join();
        return "went on";
    }

    /** As the one below, without the hint to the processor. */
    static int x, y;

    static String storeBuffering() throws InterruptedException {
        int[] r = new int[2];
        Thread a = new Thread(() -> {
            x = 1;
            r[0] = y;
        }), b = new Thread(() -> {
            y = 1;
            r[1] = x;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return "" + r[0] + r[1];
    }

    static volatile int v, w;

    static String withVolatile() throws InterruptedException {
        int[] r = new int[2];
        Thread a = new Thread(() -> {
            v = 1;
            r[0] = w;
        }), b = new Thread(() -> {
            w = 1;
            r[1] = v;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return "" + r[0] + r[1];
    }

    /** With threads that take turns 00 can't be found, and "always" would be wrong: Java allows it. */
    @Test
    void fieldsThatAProcessorMayShowLateAreNamed() {
        Search s = Determino.search(BoundTest::storeBuffering);
        assertEquals(java.util.Set.of("BoundTest.x", "BoundTest.y"), s.unordered());
        assertTrue(s.toString().contains("Threads share BoundTest.x, BoundTest.y with neither volatile nor a lock"), s.toString());
        String e = assertThrows(AssertionError.class, () -> s.assertAlways(o -> !o.equals("00"))).getMessage();
        assertTrue(e.startsWith("held in every order that was tried, but only with threads that take turns"), e);
        s.assertAlwaysWithinBound(o -> !o.equals("00"));
        Determino.on(Platform.hotspot(Platform.Arch.X86_64, Platform.Tier.C2)).search(BoundTest::storeBuffering).assertSometimes("00");

        Search ordered = Determino.search(BoundTest::withVolatile);
        assertEquals(java.util.Set.of(), ordered.unordered());
        ordered.assertAlways(o -> !o.equals("00"));
    }

    @Test
    void aThreadThatGoesRoundForLongLetsTheOthersGo() {
        Search s = Determino.on(Platform.sequential()).by(Orders.depthFirst()).search(BoundTest::waitsAtWork, 5);
        assertEquals(Set.of("went on"), s.outcomes());
    }

    /** Depth first takes the step offered first. Were that the spinning thread's each time, no run of it would end. */
    @Test
    void aThreadThatSpinsLetsTheOthersGo() {
        Search s = Determino.on(Platform.sequential()).by(Orders.depthFirst()).search(BoundTest::waitsAndCounts, 5);
        assertEquals(Set.of("went on"), s.outcomes());
    }

    static String waitsForASleeper() throws InterruptedException {
        go = false;
        Thread other = new Thread(() -> {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            go = true;
        }, "other");
        other.start();
        while (!go) {}
        other.join();
        return "went on";
    }

    /** Time passes by itself only when no thread can go on. This one always can, and yet the other's sleep must end. */
    @Test
    void aSleepEndsWhileAnotherThreadGoesRound() {
        Search s = Determino.search(BoundTest::waitsForASleeper);
        assertEquals(Set.of("went on"), s.outcomes());
        assertTrue(s.finished(), s.toString());
        assertEquals("went on", Determino.again(BoundTest::waitsForASleeper, s.run("went on").text()).outcome());
    }

    static String takesWhatNeverComes() throws InterruptedException {
        ArrayBlockingQueue<Integer> q = new ArrayBlockingQueue<>(1);
        go = false;
        Thread other = new Thread(() -> q.offer(go ? 1 : 2), "other");
        other.start();
        go = true;
        other.join();
        while (q.peek() == 2) {}
        return "went on";
    }

    /** A run in a random order that goes round for ever says so, and isn't dropped as one that took too long. */
    @Test
    void oneThreadGoingRoundInARandomOrder() {
        Search s = Determino.search(BoundTest::takesWhatNeverComes, 10);
        assertEquals(2, s.outcomes().size(), s.toString());
        assertFalse(s.toString().contains("went on for so many steps"), s.toString());
    }

    @Test
    void theAnswerSaysWhatWasSkipped() {
        Search s = Determino.search(BoundTest::oneEach, 1000), plain = Determino.on(Platform.sequential()).plainly().search(BoundTest::oneEach, 100_000);
        assertTrue(s.finished() && plain.finished(), plain.toString());
        assertEquals(Set.of("1,1", "1,2", "2,1"), plain.outcomes());
        assertEquals(plain.outcomes(), s.outcomes());
        assertTrue(plain.toString().contains("Every order was tried, in ") && plain.skipped().isEmpty(), plain.toString());
        assertTrue(s.toString().contains("Every order was tried but for those skipped, in ") && s.toString().contains("Skipped, as nothing new: states seen before, stops at places where no two threads were found to meet"), s.toString());
    }

    /** Another search comes in as one class; what it finds is made again like any other run, and it doesn't claim to have tried everything. */
    @Test
    void aRandomWalkFindsItTooAndNeverSaysEverything() {
        Search s = Determino.on(Platform.sequential()).by(Orders.randomWalk(1)).search(BoundTest::oneEach, 200);
        assertEquals(Set.of("1,1", "1,2", "2,1"), s.outcomes());
        assertEquals("1,1", s.run("1,1").again().outcome());
        assertEquals(java.util.List.of(Skips.STOPS_AT_QUIET_PLACES, Skips.WHO_INITIALIZES_THE_JDK), s.skipped());
        assertTrue(s.toString().contains("\nNot always so in earnest: the JDK's own classes are initialized before the program's threads start"), s.toString());
        String e = assertThrows(AssertionError.class, () -> s.assertAlways(o -> true)).getMessage();
        assertTrue(e.contains("(random walk, seed 1) stopped at its bound, after 200 runs: this one never tries everything"), e);
        s.assertAlwaysWithinBound(o -> true);
    }

    static String locksInTwoOrders() throws InterruptedException {
        ReentrantLock a = new ReentrantLock(), b = new ReentrantLock();
        Thread ann = new Thread(() -> both(a, b), "Ann");
        ann.start();
        both(b, a);
        ann.join();
        return "done";
    }

    private static void both(ReentrantLock one, ReentrantLock two) {
        one.lock();
        two.lock();
        two.unlock();
        one.unlock();
    }

    /** Depth first alone stays with the ends of its first run: it had no deadlock here after 20,000 runs. Of a few random orders, nearly every second has it. */
    @Test
    void randomOrdersBetweenFindWhatDepthFirstDoesNot() {
        Search s = Determino.search(BoundTest::locksInTwoOrders, 100);
        assertEquals(1, s.outcomes(Ending.STUCK).size(), s.toString());
        String stuck = s.outcomes(Ending.STUCK).iterator().next();
        assertTrue(s.firstIn(stuck) <= 20, s.firstIn(stuck) + "\n" + s);
        assertEquals(stuck, s.run(stuck).again().outcome());
        assertThrows(AssertionError.class, () -> s.assertNever(Ending.STUCK));
        assertTrue(Determino.on(Platform.sequential()).by(Orders.depthFirst()).search(BoundTest::locksInTwoOrders, 500).outcomes(Ending.STUCK).isEmpty());
    }

    static int oneLockTwice() throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        int[] n = new int[1];
        Runnable adds = () -> {
            lock.lock();
            n[0]++;
            lock.unlock();
        };
        Thread ann = new Thread(adds, "Ann");
        Thread bob = new Thread(adds, "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        return n[0];
    }

    /** By states seen it had not ended after 20,000 runs. A search that stops so names the other way. */
    @Test
    @Tag("slow")
    void twoUsesOfALockAreSearchedToTheEndByOrders() {
        Search s = Determino.on(Platform.sequential()).without(Skips.STATES_SEEN).search(BoundTest::oneLockTwice, 20_000);
        s.assertAlways(o -> o.equals("2"));
        System.out.println(s);
    }

    @Test
    void aSearchThatStopsNamesTheOtherWay() {
        String other = "Another way of skipping may come to the end: Determino.on(...).without(Skips.STATES_SEEN)";
        Search s = Determino.search(BoundTest::oneLockTwice, 100);
        assertTrue(s.toString().contains(other), s.toString());
        assertTrue(assertThrows(AssertionError.class, () -> s.assertAlways(o -> true)).getMessage().contains(other));
        assertFalse(Determino.on(Platform.sequential()).without(Skips.STATES_SEEN).search(BoundTest::oneLockTwice, 100).toString().contains(other));
    }

    static volatile boolean never;

    static String mayCountForEver() throws InterruptedException {
        go = false;
        Thread other = new Thread(() -> go = true, "other");
        other.start();
        if (!go) {
            for (long turns = 0; !never; turns++) {} // each turn makes another state, so nothing comes back
        }
        other.join();
        return "went on";
    }

    /** One order ends and one goes on until it is cut: what is known then is not "always". */
    @Test
    void aRunThatWasCutIsNotEverythingTried() {
        // One thread's reading looks as if nobody else touched the place, as long as the other never comes to its turn: so the place counts as shared.
        Determino.search(BoundTest::goesRound, 100).assertAlways("went on"::equals);
        Search s = Determino.on(Platform.sequential()).without(Skips.STATES_SEEN).search(BoundTest::mayCountForEver, 50);
        assertEquals(1, s.outcomes(Ending.CUT).size(), s.toString());
        assertTrue(s.outcomes().contains("went on"), s.toString());
        String e = assertThrows(AssertionError.class, () -> s.assertAlways("went on"::equals)).getMessage();
        assertTrue(e.contains("a run did not end, and was stopped"), e);
    }

    static String swallowsItsInterrupt() throws InterruptedException {
        Thread worker = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    // the mistake: the mark is gone, and nobody interrupts a second time
                }
            }
        }, "worker");
        worker.start();
        worker.interrupt();
        worker.join();
        return "done";
    }

    static boolean stop;

    static String waitsForAPlainFlag() throws InterruptedException {
        stop = false;
        Thread worker = new Thread(() -> {
            while (!stop) {}
        }, "worker");
        worker.start();
        stop = true;
        worker.join();
        return "done";
    }

    static String neverEnds() {
        for (long turns = 0; !never; turns++) {}
        return "done";
    }

    /** None of the four assertions passes over a run that had to be stopped, nor one that asks for the impossible. */
    @Test
    void aRunThatWasStoppedFailsEveryAssertion() {
        Setup arm = Determino.on(Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2));
        for (Search s : new Search[] {Determino.search(BoundTest::swallowsItsInterrupt, 30), arm.search(BoundTest::waitsForAPlainFlag, 1000), Determino.search(BoundTest::neverEnds, 5)}) {
            System.out.println(s);
            for (Runnable passes : new Runnable[] {() -> s.assertAlways(o -> true), () -> s.assertAlwaysWithinBound(o -> true), () -> s.assertAlwaysWithinBound(o -> false),
                    () -> s.assertNever(Ending.THREW), () -> s.assertNeverWithinBound(Ending.THREW)}) {
                String e = assertThrows(AssertionError.class, passes::run).getMessage();
                assertTrue(e.contains("did not end, and was stopped") || e.contains("goes round") || e.contains("an outcome breaks the rule"), e);
            }
        }
    }

    /** There is no world after the last step of a run that was stopped, and it says so. */
    @Test
    void theEndOfARunThatWasStopped() {
        Run run = Determino.on(Platform.sequential()).run(BoundTest::neverEnds);
        assertEquals(Ending.CUT, run.ending());
        assertTrue(assertThrows(IllegalStateException.class, () -> run.at(run.steps()).world()).getMessage().contains("it was stopped before"));
    }

    /** Leaving out what follows a world that was there before loses no outcome of the toy examples. */
    @Test
    void theSameOutcomesAsThePlainSearch() {
        for (Platform on : new Platform[] {Platform.sequential(), Platform.hotspot(Platform.Arch.X86_64, Platform.Tier.C2)}) {
            for (Program p : new Program[] {ToyExamplesTest::locksInTwoOrders, ToyExamplesTest::waitsWithoutLooking, ToyExamplesTest::merge, MomentTest::twoAdds}) {
                Search plain = Determino.on(on).without(Skips.STATES_SEEN).search(p, 5000);
                Search s = Determino.on(on).search(p, 5000);
                assertTrue(plain.finished() && s.finished(), plain + "\n" + s);
                assertEquals(plain.outcomes(), s.outcomes());
            }
        }
    }
}
