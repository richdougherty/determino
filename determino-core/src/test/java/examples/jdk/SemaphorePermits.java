package examples.jdk;
import java.util.concurrent.*; import java.util.concurrent.atomic.*;
public class SemaphorePermits {
    static Semaphore sem = new Semaphore(2); static AtomicInteger inside = new AtomicInteger(), max = new AtomicInteger(), violations = new AtomicInteger();
    public static void main(String[] a) throws Exception {
        Runnable r = () -> { try { sem.acquire(); int n = inside.incrementAndGet(); max.accumulateAndGet(n, Math::max); if (n > 2) violations.incrementAndGet(); Thread.sleep(1); inside.decrementAndGet(); sem.release(); } catch (Exception e) {} };
        Thread[] ts = new Thread[4]; for (int i = 0; i < 4; i++) { ts[i] = new Thread(r); ts[i].start(); }
        for (Thread t : ts) t.join();
        int drain = sem.drainPermits();
        System.out.println("maxInside=" + max + " violations=" + violations + " permitsLeft=" + drain);
    }
}
