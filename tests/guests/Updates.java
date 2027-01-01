import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/** Two threads add to one value after another; to some of them so that the other's can be lost. */
public class Updates {
    static int apart, apartInLock, together, checkedTwice, inTurn, afterJoin;
    static volatile int volatiles, volatileInLock, onlySet;
    static final AtomicInteger set = new AtomicInteger(), added = new AtomicInteger();
    static final ReentrantLock guard = new ReentrantLock();

    static synchronized int getApart() {
        return apart;
    }

    static synchronized void setApart(int n) {
        apart = n;
    }

    static void both() {
        setApart(getApart() + 1);
        guard.lock();
        int was = apartInLock;
        guard.unlock();
        guard.lock();
        apartInLock = was + 1;
        guard.unlock();
        volatiles++;
        set.set(set.get() + 1);

        // None of these can be lost.
        added.incrementAndGet();
        if (added.get() < 100) {
            added.getAndAdd(2);
        }
        onlySet = 1;
        synchronized (Updates.class) {
            together++;
            volatileInLock++;
        }
        synchronized (Updates.class) {
            if (checkedTwice > 5) {
                return;
            }
        }
        synchronized (Updates.class) {
            if (checkedTwice < 5) {
                checkedTwice++;
            }
        }
    }

    /** Who gets it stores after its constructor did, whoever that was. */
    static class Handed {
        volatile int left;

        Handed() {
            left = 3;
        }
    }

    /** The other thread gets this one while the constructor is still on its way. */
    static class Early {
        volatile int left;

        Early() {
            early = this;
            isEarly.countDown();
            awaits(isRead);
            left = 3;
        }
    }

    static void awaits(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    static Early early;
    static final CountDownLatch isEarly = new CountDownLatch(1), isRead = new CountDownLatch(1);
    static Handed handed;
    static final CountDownLatch isHanded = new CountDownLatch(1);

    static synchronized int getAfterJoin() {
        return afterJoin;
    }

    static synchronized void setAfterJoin(int n) {
        afterJoin = n;
    }

    public static void main(String[] args) throws Exception {
        setAfterJoin(getAfterJoin() + 1);
        Thread a = new Thread(() -> {
            both();
            setAfterJoin(getAfterJoin() + 1);
            handed = new Handed();
            isHanded.countDown();
            new Early();
        }, "a");
        Thread b = new Thread(() -> {
            both();
            awaits(isHanded);
            handed.left--;
            awaits(isEarly);
            int was = early.left;
            isRead.countDown();
            early.left = was - 1;
        }, "b");
        a.start();
        b.start();
        a.join();
        b.join();
        setAfterJoin(getAfterJoin() + 1);
    }
}
