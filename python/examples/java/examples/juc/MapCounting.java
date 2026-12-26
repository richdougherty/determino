package examples.juc;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Counting words in a {@code ConcurrentHashMap} from several threads. Each map operation is
 * atomic, but a sequence of them isn't: the classic check-then-act bugs.
 */
public final class MapCounting {
    public enum Bug {
        NONE,
        /** {@code get} then {@code put}: two threads read the same count and one increment is lost. */
        GET_THEN_PUT,
        /** {@code putIfAbsent} of a fresh counter, then {@code get}: correct. Kept as a contrast. */
        PUT_IF_ABSENT_COUNTER,
        /** A counter made atomically, then bumped with a plain read-modify-write. */
        PLAIN_INCREMENT
    }

    public static String scenario(String bug) throws InterruptedException {
        Bug b = Bug.valueOf(bug);
        ConcurrentMap<String, Integer> counts = new ConcurrentHashMap<>();
        ConcurrentMap<String, AtomicInteger> atomics = new ConcurrentHashMap<>();
        ConcurrentMap<String, int[]> cells = new ConcurrentHashMap<>();
        Runnable worker = () -> {
            for (int i = 0; i < 3; i++) {
                switch (b) {
                    case NONE -> counts.merge("w", 1, Integer::sum);
                    case GET_THEN_PUT -> {
                        Integer n = counts.get("w");
                        counts.put("w", n == null ? 1 : n + 1);
                    }
                    case PUT_IF_ABSENT_COUNTER -> {
                        atomics.putIfAbsent("w", new AtomicInteger());
                        atomics.get("w").incrementAndGet();
                    }
                    case PLAIN_INCREMENT -> cells.computeIfAbsent("w", k -> new int[1])[0]++;
                }
            }
        };
        Thread t1 = new Thread(worker, "t1");
        Thread t2 = new Thread(worker, "t2");
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        int total = switch (b) {
            case NONE, GET_THEN_PUT -> counts.get("w");
            case PUT_IF_ABSENT_COUNTER -> atomics.get("w").get();
            case PLAIN_INCREMENT -> cells.get("w")[0];
        };
        return "w=" + total;
    }
}
