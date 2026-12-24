package examples.jdk;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
public class CyclicBarrierParties {
    public static void main(String[] a) throws Exception {
        CyclicBarrier b = new CyclicBarrier(3);
        AtomicInteger broken = new AtomicInteger(), passed = new AtomicInteger(); AtomicInteger concurrent = new AtomicInteger(), max = new AtomicInteger();
        Runnable r = () -> { try { concurrent.incrementAndGet(); max.accumulateAndGet(concurrent.get(), Math::max); b.await(1, TimeUnit.SECONDS); concurrent.decrementAndGet(); passed.incrementAndGet(); } catch (Exception e) { broken.incrementAndGet(); } };
        Thread t1 = new Thread(r), t2 = new Thread(r); t1.start(); t2.start();
        try { b.await(1, TimeUnit.SECONDS); } catch (Exception e) { broken.incrementAndGet(); }
        t1.join(); t2.join();
        System.out.println("passed=" + passed + " broken=" + broken + " maxConcurrentAtBarrier=" + max + " waiting=" + b.getNumberWaiting());
    }
}
