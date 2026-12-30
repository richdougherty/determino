import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.concurrent.locks.StampedLock;

/** A cache in the order of use: its `get` changes it, and is called under the lock for reading. */
class SharedReads {
    static final Map<String, Integer> prices = new LinkedHashMap<>(16, 0.75f, true);
    static final ReadWriteLock lock = new ReentrantReadWriteLock();
    static final StampedLock stamped = new StampedLock();
    static int version;
    static int hits;

    static void put(String what, int price) {
        lock.writeLock().lock();
        try {
            prices.put(what, price);
            version++;
        } finally {
            lock.writeLock().unlock();
        }
    }

    static int get(String what) {
        lock.readLock().lock();
        try {
            return prices.get(what) + version;
        } finally {
            lock.readLock().unlock();
        }
    }

    static void hit() {
        long stamp = stamped.readLock();
        hits++;
        stamped.unlockRead(stamp);
    }

    static void serve(String mine, boolean putsFirst) {
        if (putsFirst) {
            put(mine, 3);
        }
        get("bread");
        get("cake");
        hit();
        if (!putsFirst) {
            put(mine, 3);
        }
    }

    public static void main(String[] args) throws Exception {
        put("bread", 1);
        put("cake", 2);
        Thread ann = new Thread(() -> serve("tea", true), "ann"), bob = new Thread(() -> serve("milk", false), "bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        System.out.println(prices.size() + " " + version);
    }
}
