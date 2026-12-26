import java.util.concurrent.ConcurrentHashMap;

/** Puts keys into a map, and again if a put throws, as may be done with a put. */
public class Resize {
    static final ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();

    static void puts(int from, int to) {
        for (int i = from; i < to; i++) {
            try {
                map.put(i, i);
            } catch (OutOfMemoryError e) {
                System.out.println("put " + i + ": " + e + "; the map has it: " + map.containsKey(i));
                map.put(i, i);
            }
        }
    }

    public static void main(String[] args) {
        puts(0, 12);
        System.out.println("12 keys");
        puts(12, 1000);
        System.out.println("1000 keys, size " + map.size());
    }
}
