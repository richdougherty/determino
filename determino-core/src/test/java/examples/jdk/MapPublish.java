package examples.jdk;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Publishing through a real {@code ConcurrentHashMap}: a plain field written before the object is put in the
 * map, and read by a thread that got it from the map. The map's put and get are a release and an acquire on a real
 * JVM, so the read sees the write: {@code 1}, or {@code none} if the get came first. {@code 0} would be a false bug.
 */
public final class MapPublish {
    int x;

    public static String scenario() throws InterruptedException {
        ConcurrentHashMap<String, MapPublish> map = new ConcurrentHashMap<>();
        String[] r = {"none"};
        Thread a = new Thread(() -> {
            MapPublish o = new MapPublish();
            o.x = 1;
            map.put("k", o);
        }, "A");
        Thread b = new Thread(() -> {
            MapPublish p = map.get("k");
            if (p != null) {
                r[0] = String.valueOf(p.x);
            }
        }, "B");
        a.start();
        b.start();
        a.join();
        b.join();
        return r[0];
    }
}
