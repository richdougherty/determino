package examples.faults;

import java.util.concurrent.ConcurrentSkipListMap;

/** Debugging: ConcurrentSkipListMap inside the sandbox. */
public final class SkipListProbe {
    private SkipListProbe() {}

    public static String single(String n) {
        ConcurrentSkipListMap<Integer, Integer> m = new ConcurrentSkipListMap<>();
        int count = Integer.parseInt(n);
        for (int i = 0; i < count; i++) {
            m.put(i, i);
        }
        int it = 0;
        for (Integer k : m.keySet()) {
            it++;
        }
        return "size=" + m.size() + " iter=" + it;
    }

    public static String singleRemove(String n) {
        ConcurrentSkipListMap<Integer, Integer> m = new ConcurrentSkipListMap<>();
        int count = Integer.parseInt(n);
        for (int i = 0; i < count; i++) {
            m.put(i, i);
            if (i % 3 == 2) {
                m.remove(i - 1);
            }
        }
        int it = 0;
        for (Integer k : m.keySet()) {
            it++;
        }
        return "size=" + m.size() + " iter=" + it;
    }
}
