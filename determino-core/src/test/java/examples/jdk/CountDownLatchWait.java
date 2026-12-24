package examples.jdk;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.*;
public class CountDownLatchWait {
    public static void main(String[] a) throws Exception {
        CountDownLatch latch = new CountDownLatch(2);
        AtomicInteger early = new AtomicInteger(), ok = new AtomicInteger();
        Thread w1 = new Thread(() -> latch.countDown()), w2 = new Thread(() -> latch.countDown());
        Thread waiter = new Thread(() -> { try { if (latch.await(1, TimeUnit.MILLISECONDS)) ok.incrementAndGet(); else early.incrementAndGet(); } catch (Exception e) {} });
        w1.start(); w2.start(); waiter.start();
        boolean mainOk = latch.await(1, TimeUnit.SECONDS);
        w1.join(); w2.join(); waiter.join();
        System.out.println("main=" + mainOk + " ok=" + ok + " early=" + early + " count=" + latch.getCount());
    }
}
