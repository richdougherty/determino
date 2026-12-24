package examples.jdk;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Puts distinct keys into a ConcurrentHashMap (a THREAD_SAFE copy), whose code locks a bin's first node to add to it. */
public final class MapBins {
    private MapBins() {}

    public static String put(String keys) {
        int n = Integer.parseInt(keys);
        Map<Integer, Integer> m = new ConcurrentHashMap<>();
        for (int i = 0; i < n; i++) {
            m.put(i * 31, i); // Spread over and sharing bins as the table grows.
        }
        return "size=" + m.size();
    }

    /**
     * Keys 0 and 16 share a bin of the 16 a new map has. Each round adds both and removes both: the map never holds more
     * than two entries, yet each round makes two new nodes, and its code locks each (the bin's first node) once.
     */
    public static String churn(String rounds) {
        int n = Integer.parseInt(rounds);
        Map<Integer, Integer> m = new ConcurrentHashMap<>();
        for (int i = 0; i < n; i++) {
            m.put(0, i);
            m.put(16, i);
            m.remove(0);
            m.remove(16);
        }
        return "size=" + m.size();
    }
}
