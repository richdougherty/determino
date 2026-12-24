package examples.jdk;
import java.util.List;
import java.util.concurrent.*; import java.util.concurrent.atomic.*;
public class ConcurrentMaps {
    public static void main(String[] a) throws Exception {
        ConcurrentHashMap<String, AtomicInteger> m = new ConcurrentHashMap<>();
        ConcurrentSkipListMap<Integer, Integer> s = new ConcurrentSkipListMap<>();
        int n = 200;
        Runnable r = () -> { for (int i = 0; i < n; i++) { m.computeIfAbsent("k" + (i % 5), k -> new AtomicInteger()).incrementAndGet(); s.merge(i, 1, Integer::sum); } };
        Thread t1 = new Thread(r), t2 = new Thread(r); t1.start(); t2.start(); t1.join(); t2.join();
        int total = 0; for (AtomicInteger v : m.values()) total += v.get();
        int stotal = 0; for (int v : s.values()) stotal += v;
        CopyOnWriteArrayList<Integer> cow = new CopyOnWriteArrayList<>(List.of(3, 1, 2)); cow.sort(null);
        ConcurrentLinkedDeque<String> d = new ConcurrentLinkedDeque<>(); d.addLast("a"); d.addFirst("b");
        System.out.println("chm=" + m.size() + " total=" + total + " skip=" + s.size() + " stotal=" + stotal + " cow=" + cow + " deque=" + d + " recursive=" + rec(new ConcurrentHashMap<>()));
    }
    static Integer rec(ConcurrentHashMap<Integer, Integer> m) { try { return m.computeIfAbsent(1, k -> m.computeIfAbsent(2, x -> 5)); } catch (IllegalStateException e) { return -1; } }
}
