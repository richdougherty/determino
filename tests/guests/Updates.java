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
        }, "a");
        Thread b = new Thread(Updates::both, "b");
        a.start();
        b.start();
        a.join();
        b.join();
        setAfterJoin(getAfterJoin() + 1);
    }
}
