package examples.juc;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** The JDK's executors, futures and concurrent map, used the ordinary way. */
public final class ExecutorProbe {
    public static String pool() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<Integer>> futures = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            int n = i;
            futures.add(pool.submit(() -> n * n));
        }
        int sum = 0;
        for (Future<Integer> f : futures) {
            sum += f.get();
        }
        pool.shutdown();
        boolean done = pool.awaitTermination(1, TimeUnit.SECONDS);
        return "sum=" + sum + " terminated=" + done;
    }

    public static String map() throws Exception {
        ConcurrentHashMap<String, Integer> map = new ConcurrentHashMap<>();
        Runnable adder = () -> {
            for (int i = 0; i < 5; i++) {
                map.merge("k" + (i % 2), 1, Integer::sum);
            }
        };
        Thread a = new Thread(adder);
        Thread b = new Thread(adder);
        a.start();
        b.start();
        a.join();
        b.join();
        return "k0=" + map.get("k0") + " k1=" + map.get("k1");
    }

    public static String completable() throws Exception {
        CompletableFuture<Integer> f = CompletableFuture.supplyAsync(() -> 6).thenApply(x -> x * 7);
        return "result=" + f.get();
    }
}
