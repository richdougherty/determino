package examples.reuse;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** A record's own methods, linked when first called. */
public class Records {
    private record Pair(int id, Object value) {}

    public static void main(String[] args) throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        Pair p = new Pair(1, List.of(n));
        Thread t = new Thread(n::incrementAndGet);
        t.start();
        System.out.println(p + " " + p.equals(new Pair(1, List.of())) + " " + new Pair(2, "a").hashCode());
        t.join();
    }
}
