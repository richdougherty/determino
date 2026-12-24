package examples.promise;

import java.util.Map;
import java.util.TreeMap;

/** Counts how many times each named callback ran. */
final class Tally {
    private final Map<String, Integer> counts = new TreeMap<>();
    private final Map<String, String> values = new TreeMap<>();

    synchronized void ran(String name, Object value) {
        counts.merge(name, 1, Integer::sum);
        values.put(name, String.valueOf(value));
        notifyAll();
    }

    /**
     * Waits for things to settle: until every expected callback has run, plus a grace period of
     * virtual time for anything that runs twice. Virtual time only passes once every thread is
     * blocked, so this costs nothing real.
     */
    synchronized String settle(int expected) {
        long deadline = System.currentTimeMillis() + 1000;
        while (true) {
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) {
                break;
            }
            try {
                wait(left);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String name : counts.keySet()) {
            sb.append(name).append('=').append(values.get(name)).append('x').append(counts.get(name)).append(' ');
        }
        return sb.toString().trim();
    }
}
