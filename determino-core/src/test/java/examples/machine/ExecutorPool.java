package examples.machine;
import java.util.concurrent.*;
public class ExecutorPool {
    public static void main(String[] a) throws Exception {
        BlockingQueue<Integer> q = new LinkedBlockingQueue<>();
        int n = 50;
        Thread p1 = new Thread(() -> { for (int i = 0; i < n; i++) q.add(i); });
        Thread p2 = new Thread(() -> { for (int i = 0; i < n; i++) q.add(1000 + i); });
        long sum = 0; int count = 0;
        p1.start(); p2.start();
        while (count < 2 * n) { sum += q.take(); count++; }
        p1.join(); p2.join();
        ExecutorService ex = Executors.newFixedThreadPool(2);
        java.util.List<Future<Integer>> fs = new java.util.ArrayList<>();
        for (int i = 1; i <= 10; i++) { final int v = i; fs.add(ex.submit(() -> v * v)); }
        long sq = 0; for (Future<Integer> f : fs) sq += f.get();
        ex.shutdown();
        System.out.println("sum=" + sum + " squares=" + sq);
    }
}
