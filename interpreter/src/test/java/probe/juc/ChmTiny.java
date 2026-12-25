package probe.juc;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Two threads putIfAbsent their own value for one key in a ConcurrentHashMap: exactly one of them is told null (it
 * won), the other is told the winner's value, and the map holds the winner's value.
 */
public class ChmTiny {
    public static Object run() throws Exception {
        ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>();
        String[] told = new String[2];
        Thread a = new Thread(() -> told[0] = map.putIfAbsent("k", "a"));
        Thread b = new Thread(() -> told[1] = map.putIfAbsent("k", "b"));
        a.start();
        b.start();
        a.join();
        b.join();
        return told[0] + "," + told[1] + " holds " + map.get("k");
    }
}
