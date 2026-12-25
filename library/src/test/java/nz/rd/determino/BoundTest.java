package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.locks.ReentrantLock;
import nz.rd.determino.interp.Ending;
import nz.rd.determino.interp.Platform;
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
        assertTrue(s.toString().contains("(depth first) stopped at its bound, after 60 runs, 6 of them in random orders") && s.toString().contains(" rounds that each ended"), s.toString());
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
    @Test
    void theAnswerSaysWhatWasSkipped() {
        Search s = Determino.search(BoundTest::oneEach, 1000), plain = Determino.on(Platform.sequential()).plainly().search(BoundTest::oneEach, 100_000);
        assertTrue(s.finished() && plain.finished(), plain.toString());
        assertEquals(Set.of("1,1", "1,2", "2,1"), plain.outcomes());
        assertEquals(plain.outcomes(), s.outcomes());
        assertTrue(plain.toString().contains("Every order was tried, in ") && plain.skipped().isEmpty(), plain.toString());
        assertTrue(s.toString().contains("Every order was tried but for those skipped, in ") && s.toString().contains("Skipped, as nothing new: states seen before, stops at places not found raced on"), s.toString());
    }

    /** Another search comes in as one class; what it finds is made again like any other run, and it doesn't claim to have tried everything. */
    @Test
    void aRandomWalkFindsItTooAndNeverSaysEverything() {
        Search s = Determino.on(Platform.sequential()).by(Orders.randomWalk(1)).search(BoundTest::oneEach, 200);
        assertEquals(Set.of("1,1", "1,2", "2,1"), s.outcomes());
        assertEquals("1,1", s.run("1,1").again().outcome());
        assertEquals(java.util.List.of(Skips.STOPS_AT_QUIET_PLACES, Skips.WHO_INITIALIZES_THE_JDK), s.skipped());
        assertTrue(s.toString().contains("\nSkipped, though it can happen: which thread initializes a class of the JDK's"), s.toString());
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
    void whereDepthFirstStopsRandomOrdersGoOn() {
        Search s = Determino.search(BoundTest::locksInTwoOrders, 500);
        assertEquals(1, s.outcomes(Ending.STUCK).size(), s.toString());
        assertTrue(s.runs() == 500 && s.toString().contains("(random orders)") && s.toString().contains("after 500 runs, 50 of them in random orders"), s.toString());
        String stuck = s.outcomes(Ending.STUCK).iterator().next();
        assertEquals(stuck, s.run(stuck).again().outcome());
        assertThrows(AssertionError.class, () -> s.assertNever(Ending.STUCK));
        assertTrue(Determino.on(Platform.sequential()).by(Orders.depthFirst()).search(BoundTest::locksInTwoOrders, 500).outcomes(Ending.STUCK).isEmpty());
    }

    /** The search by independent steps tries the order in which other never comes to its turn; that run is cut, and is no failure of the program's. */
    @Test
    void aRunThatWasCutIsNotEverythingTried() {
        // One thread's reading looks as if nobody else touched the place, as long as the other never comes to its turn: so the place counts as shared.
        Determino.search(BoundTest::goesRound, 100).assertAlways("went on"::equals);
        Search plain = Determino.on(Platform.sequential()).without(Skips.STATES_SEEN).search(BoundTest::goesRound, 3);
        assertFalse(plain.outcomes(Ending.CUT).isEmpty(), plain.toString());
        String e = assertThrows(AssertionError.class, () -> plain.assertAlways("went on"::equals)).getMessage();
        assertTrue(e.contains("some runs were cut"), e);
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
