package probe;

import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** ConcurrentHashMap, alone and from two threads. */
public class Maps {
    public static Object run() throws InterruptedException {
        StringBuilder out = new StringBuilder();
        ConcurrentHashMap<String, Integer> m = new ConcurrentHashMap<>();
        out.append(m.put("a", 1)).append(m.put("a", 2)).append(m.get("a")).append(m.get("zz"));
        out.append(m.computeIfAbsent("b", k -> 7)).append(m.computeIfAbsent("b", k -> 8));
        out.append(m.merge("b", 5, Integer::sum)).append(m.putIfAbsent("c", 3)).append(m.remove("a")).append(m.size()).append(m.containsKey("c")).append(' ');
        for (int i = 0; i < 40; i++) {
            m.put("k" + i, i);
        }
        int sum = 0;
        for (int v : m.values()) {
            sum += v;
        }
        out.append(m.size()).append(' ').append(sum).append(' ');

        ConcurrentHashMap<String, Integer> shared = new ConcurrentHashMap<>();
        AtomicInteger calls = new AtomicInteger();
        Thread t1 = new Thread(() -> {
            shared.computeIfAbsent("same", k -> calls.incrementAndGet() * 100);
            shared.computeIfAbsent("one", k -> 1);
            for (int i = 0; i < 10; i++) {
                shared.merge("count", 1, Integer::sum);
            }
        });
        Thread t2 = new Thread(() -> {
            shared.computeIfAbsent("same", k -> calls.incrementAndGet() * 100);
            shared.computeIfAbsent("two", k -> 2);
            for (int i = 0; i < 10; i++) {
                shared.merge("count", 1, Integer::sum);
            }
        });
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        out.append(calls.get()).append(' ').append(new TreeMap<>(shared));
        return out.toString();
    }
}
