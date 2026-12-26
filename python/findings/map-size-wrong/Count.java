import java.util.concurrent.ConcurrentHashMap;

/** Two threads put different keys into a map, and again if a put throws. */
public class Count {
    static final ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>();

    static void puts(String key) {
        try {
            map.put(key, key);
        } catch (OutOfMemoryError e) {
            System.out.println("put " + key + ": " + e);
            map.put(key, key);
        }
    }

    public static void main(String[] args) throws Exception {
        map.put("first", "");
        Thread a = new Thread(() -> puts("a"), "a");
        Thread b = new Thread(() -> puts("b"), "b");
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println(map.keySet() + ", size " + map.size());
        map.clear();
        map.put("new", "");
        System.out.println(map.keySet() + ", size " + map.size() + ", empty: " + map.isEmpty());
    }
}
