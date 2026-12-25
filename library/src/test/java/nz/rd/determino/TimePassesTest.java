package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.Test;

/** When a wait with a time limit may end though another thread can still go on. */
class TimePassesTest {
    static volatile int shared;
    static volatile boolean done;

    /** A thread that works through a loop of shared steps isn't waiting for anybody, however often it stands at one place. */
    @Test
    void anHourDoesNotPassBesideALongLoop() {
        assertEquals(Set.of("true"), Determino.search(TimePassesTest::steps1999, 5).outcomes());
        assertEquals(Set.of("true"), Determino.search(TimePassesTest::steps3000, 5).outcomes());
    }

    /** One that goes round on a flag which only the sleeper sets waits for it: the sleep ends. */
    @Test
    void aSleepEndsBesideAThreadThatSpinsOnAFlag() {
        assertEquals(Set.of("true"), Determino.search(TimePassesTest::spinsBesideASleepOfAnHour, 5).outcomes());
    }

    /** Time passed though somebody could go on: the run says who, where, and how much of the wait was left, as this may be what a test fails by. */
    @Test
    void aRunSaysThatTimePassedBesideAThread() {
        Run spins = Determino.search(TimePassesTest::spinsBesideASleepOfAnHour, 5).run("true");
        assertTrue(spins.told().contains("ends the timed wait of Thread-0 though main (going round at TimePassesTest.spinsBesideASleepOfAnHour(TimePassesTest.java:"), spins.told());
        assertTrue(spins.told().contains(") could go on, with 3,600 s left"), spins.told());
        Run counts = Determino.search(TimePassesTest::countsBesideASleepOfAMinute, 5).run("true");
        assertTrue(counts.told().contains("though main (at one place 2,000 times, at TimePassesTest.countsBeside(TimePassesTest.java:"), counts.told());
    }

    /** So does one that looks under a lock each time, though another that wants the lock can go on and can't by turns. */
    @Test
    void aSleepEndsBesideThreadsThatLookUnderALock() {
        assertEquals(Set.of("true"), Determino.search(TimePassesTest::twoLookUnderALock, 20).outcomes());
    }

    static boolean twoLookUnderALock() throws Exception {
        Object lock = new Object();
        Thread sleeper = setsAfter(TimeUnit.HOURS.toMillis(1));
        Thread other = new Thread(() -> looksUnder(lock));
        other.start();
        looksUnder(lock);
        other.join();
        sleeper.join();
        return done;
    }

    private static void looksUnder(Object lock) {
        while (true) {
            synchronized (lock) {
                if (done) {
                    return;
                }
            }
        }
    }

    /** So does one that counts its turns, though it never comes round to where it was. */
    @Test
    void aSleepEndsBesideAThreadThatCountsItsTurns() {
        assertEquals(Set.of("true"), Determino.search(TimePassesTest::countsBesideASleepOf20Millis, 5).outcomes());
        assertEquals(Set.of("true"), Determino.search(TimePassesTest::countsBesideASleepOfAMinute, 5).outcomes());
    }

    /** It had gone round for long when the flag was set, and hasn't looked since: what it waited for is there, and no hour passes. */
    @Test
    void anHourDoesNotPassBeforeASpinnerHasLookedAgain() {
        assertEquals(Set.of("false"), Determino.search(TimePassesTest::readyAndThenWaits, 300).outcomes());
    }

    /** The other's store may still be on its way when that one has ended, and lands after the spinner's last look. */
    @Test
    void anHourDoesNotPassBeforeASpinnerHasSeenAStoreLand() {
        for (Platform.Arch arch : Platform.Arch.values()) {
            Search s = Determino.on(Platform.hotspot(arch, Platform.Tier.C2)).search(TimePassesTest::readyAndThenEnds, 1_000);
            assertEquals(Set.of("false"), s.outcomes(), arch.name());
        }
    }

    static boolean readyAndThenEnds() throws Exception {
        Thread sleeper = setsAfter(TimeUnit.HOURS.toMillis(1));
        AtomicInteger ready = new AtomicInteger();
        Thread worker = new Thread(() -> ready.setOpaque(1));
        worker.start();
        while (ready.getOpaque() == 0) {
            Thread.onSpinWait();
        }
        boolean anHourLater = done;
        worker.join();
        sleeper.interrupt();
        return anHourLater;
    }

    /** Copying an array changes no variable of the thread's until it is done, and is no waiting. */
    @Test
    void anHourDoesNotPassBesideAnArrayCopied() {
        assertEquals(Set.of("true"), Determino.search(TimePassesTest::copies, 50).outcomes());
    }

    static boolean copies() throws Exception {
        int[] from = new int[500], to = new int[500];
        Thread t = new Thread(() -> {
            System.arraycopy(from, 0, to, 0, 500);
            done = true;
        });
        t.start();
        for (int i = 0; i < 500; i++) {
            to[i] = 1; // raced, so each element copied is a step
        }
        t.join(TimeUnit.HOURS.toMillis(1));
        return done;
    }

    static boolean readyAndThenWaits() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        Thread sleeper = setsAfter(TimeUnit.HOURS.toMillis(1));
        Thread worker = new Thread(() -> {
            shared = 1;
            try {
                go.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        worker.start();
        while (shared == 0) {
            Thread.onSpinWait();
        }
        boolean anHourLater = done;
        go.countDown();
        worker.join();
        sleeper.interrupt();
        return anHourLater;
    }

    /** A sleeper that wakes again and again beside a thread that counts: each time costs turns, and they must not use up a run's. */
    @Test
    void aSleeperWakesManyTimesBesideAThreadThatCounts() {
        assertEquals(Set.of("true"), Determino.search(TimePassesTest::countsBesideTwelveSleeps, 5).outcomes());
    }

    static boolean countsBesideTwelveSleeps() throws Exception {
        Thread t = new Thread(() -> {
            try {
                for (int i = 0; i < 12; i++) {
                    Thread.sleep(60_000);
                }
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            done = true;
        });
        t.start();
        long turns = 0;
        while (!done) {
            turns++;
        }
        t.join();
        return turns >= 0;
    }

    static boolean steps1999() throws Exception {
        return finishedWithin(1_999, TimeUnit.HOURS.toMillis(1));
    }

    static boolean steps3000() throws Exception {
        return finishedWithin(3_000, TimeUnit.HOURS.toMillis(1));
    }

    private static boolean finishedWithin(int steps, long millis) throws Exception {
        Thread t = new Thread(() -> {
            for (int i = 0; i < steps; i++) {
                shared = i;
            }
            done = true;
        });
        t.start();
        shared = -1; // raced, so each write of the loop is a step
        t.join(millis);
        return done;
    }

    static boolean spinsBesideASleepOfAnHour() throws Exception {
        Thread t = setsAfter(TimeUnit.HOURS.toMillis(1));
        while (!done) {
            Thread.onSpinWait();
        }
        t.join();
        return done;
    }

    static boolean countsBesideASleepOf20Millis() throws Exception {
        return countsBeside(20);
    }

    static boolean countsBesideASleepOfAMinute() throws Exception {
        return countsBeside(60_000);
    }

    private static boolean countsBeside(long millis) throws Exception {
        Thread t = setsAfter(millis);
        long turns = 0;
        while (!done) {
            turns++;
        }
        t.join();
        return turns >= 0;
    }

    private static Thread setsAfter(long millis) {
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException e) {
                return; // nobody needs it any more
            }
            done = true;
        });
        t.start();
        return t;
    }
}
