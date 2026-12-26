package examples.juc;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * A cache guarded by a {@code ReentrantReadWriteLock}: lookups under the read lock, misses filled
 * under the write lock. Counts how many times each value is computed: it must be once.
 */
public final class ReadWriteCache {
    public enum Bug {
        NONE,
        /** Upgrading: taking the write lock while holding the read lock. RRWL can't; it deadlocks. */
        UPGRADE,
        /** Filling the miss without re-checking under the write lock: computed twice. */
        NO_RECHECK,
        /** Filling the miss under the read lock: a racy {@code HashMap} write, computed twice. */
        WRITE_UNDER_READ_LOCK
    }

    private final Bug bug;
    private final ReadWriteLock rw = new ReentrantReadWriteLock();
    private final Map<String, String> map = new HashMap<>();
    private int computed;

    private ReadWriteCache(Bug bug) {
        this.bug = bug;
    }

    String get(String key) {
        rw.readLock().lock();
        try {
            String v = map.get(key);
            if (v != null) {
                return v;
            }
            if (bug == Bug.UPGRADE) {
                rw.writeLock().lock();
                try {
                    return fill(key);
                } finally {
                    rw.writeLock().unlock();
                }
            }
            if (bug == Bug.WRITE_UNDER_READ_LOCK) {
                return fill(key);
            }
        } finally {
            rw.readLock().unlock();
        }
        rw.writeLock().lock();
        try {
            String v = bug == Bug.NO_RECHECK ? null : map.get(key);
            return v != null ? v : fill(key);
        } finally {
            rw.writeLock().unlock();
        }
    }

    private String fill(String key) {
        String v = key.toUpperCase();
        synchronized (this) {
            computed++;
        }
        map.put(key, v);
        return v;
    }

    public static String scenario(String bug) throws InterruptedException {
        ReadWriteCache cache = new ReadWriteCache(Bug.valueOf(bug));
        String[] seen = new String[2];
        Thread a = new Thread(() -> seen[0] = cache.get("k"), "a");
        Thread b = new Thread(() -> seen[1] = cache.get("k"), "b");
        a.start();
        b.start();
        a.join();
        b.join();
        int n;
        synchronized (cache) {
            n = cache.computed;
        }
        return seen[0] + seen[1] + " computed=" + n;
    }
}
