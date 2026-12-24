package examples.faults;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Is a {@code ConcurrentHashMap} update all-or-nothing when an {@code OutOfMemoryError} strikes
 * inside it? Two threads merge counts, counting the merges that threw; if every merge either
 * applied and returned or threw without applying, applied + failed = attempted.
 */
public final class MapUnderOom {
    private MapUnderOom() {}

    public static String scenario(String op) throws InterruptedException {
        Map<Integer, Integer> map = new ConcurrentHashMap<>(2);
        AtomicInteger failed = new AtomicInteger();
        StringBuilder where = new StringBuilder();
        int perThread = 8;
        Runnable worker = () -> {
            for (int i = 0; i < perThread; i++) {
                Integer key = i % 4;
                try {
                    switch (op) {
                        case "merge" -> map.merge(key, 1, Integer::sum);
                        case "compute" -> map.compute(key, (k, v) -> v == null ? 1 : v + 1);
                        default -> throw new IllegalArgumentException(op);
                    }
                } catch (OutOfMemoryError e) {
                    failed.incrementAndGet();
                    synchronized (where) {
                        for (StackTraceElement f : e.getStackTrace()) {
                            if (f.getClassName().contains("ConcurrentHashMap")) {
                                where.append(' ').append(f.getMethodName()).append(':').append(f.getLineNumber());
                            }
                        }
                    }
                }
            }
        };
        Thread a = new Thread(worker, "a");
        Thread b = new Thread(worker, "b");
        a.start();
        b.start();
        a.join();
        b.join();
        int applied = map.values().stream().mapToInt(Integer::intValue).sum();
        return applied + failed.get() == 2 * perThread ? "consistent" : "applied=" + applied + " failed=" + failed.get() + " thrown from" + where;
    }
}
