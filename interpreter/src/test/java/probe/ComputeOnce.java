package probe;

import java.util.concurrent.ConcurrentHashMap;

/** Two threads computeIfAbsent the same key: the function must run once, and both must get its value. */
public class ComputeOnce {
    static int calls;

    public static Object run() throws InterruptedException {
        ConcurrentHashMap<String, Integer> map = new ConcurrentHashMap<>();
        int[] got = new int[2];
        Thread a = new Thread(() -> got[0] = map.computeIfAbsent("k", k -> ++calls));
        Thread b = new Thread(() -> got[1] = map.computeIfAbsent("k", k -> ++calls));
        a.start();
        b.start();
        a.join();
        b.join();
        return got[0] + "," + got[1] + "," + calls;
    }
}
