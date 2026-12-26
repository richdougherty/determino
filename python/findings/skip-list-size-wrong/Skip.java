import java.util.concurrent.ConcurrentSkipListMap;

/** One thread puts keys into a map and takes them out, and again if that throws. */
public class Skip {
    static final ConcurrentSkipListMap<Integer, Integer> map = new ConcurrentSkipListMap<>();

    static void again(Runnable what) {
        try {
            what.run();
        } catch (OutOfMemoryError e) {
            System.out.println(e);
            what.run();
        }
    }

    static int entries() {
        int n = 0;
        for (Integer ignored : map.keySet()) { n++; }
        return n;
    }

    public static void main(String[] args) {
        for (int i = 0; i < 20; i++) { int key = i; again(() -> map.put(key, key)); }
        System.out.println(entries() + " entries, size " + map.size());
        for (int i = 0; i < 10; i++) { int key = i; again(() -> map.remove(key)); }
        System.out.println(entries() + " entries, size " + map.size());
        map.clear();
        System.out.println("cleared: empty " + map.isEmpty() + ", size " + map.size());
        map.put(1, 1);
        System.out.println("one put: empty " + map.isEmpty() + ", size " + map.size());
    }
}
