package probe.cov;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

/** Executors, futures, thread locals, interrupts, handlers, daemon threads. */
public class Threads {
    static final ThreadLocal<Integer> TL = ThreadLocal.withInitial(() -> 7);

    public static Object run() throws Exception {
        StringBuilder b = new StringBuilder();
        ExecutorService ex = Executors.newFixedThreadPool(2);
        Future<Integer> f1 = ex.submit(() -> 6 * 7); Future<String> f2 = ex.submit(() -> "s" + TL.get());
        b.append(f1.get()).append(f2.get()).append(' ');
        Future<?> bad = ex.submit(() -> { throw new IllegalStateException("x"); });
        try { bad.get(); } catch (ExecutionException e) { b.append(e.getCause().getMessage()).append(' '); }
        ex.shutdown(); b.append(ex.awaitTermination(1, TimeUnit.SECONDS)).append(' ');
        TL.set(9); int[] other = new int[1]; Thread t = new Thread(() -> other[0] = TL.get()); t.start(); t.join(); b.append(TL.get()).append(other[0]).append(' ');
        String[] how = new String[3];
        Thread sl = new Thread(() -> { try { Thread.sleep(100000); how[0] = "slept"; } catch (InterruptedException e) { how[0] = "int" + Thread.currentThread().isInterrupted(); } });
        sl.start(); sl.interrupt(); sl.join();
        Object lock = new Object();
        Thread w = new Thread(() -> { synchronized (lock) { try { lock.wait(); how[1] = "woke"; } catch (InterruptedException e) { how[1] = "wint"; } } });
        w.start(); w.interrupt(); w.join();
        Thread pk = new Thread(() -> { while (!Thread.currentThread().isInterrupted()) LockSupport.park(); how[2] = "pint" + Thread.interrupted() + Thread.interrupted(); });
        pk.start(); pk.interrupt(); pk.join();
        b.append(how[0]).append(how[1]).append(how[2]).append(' ');
        String[] caught = new String[1]; Thread u = new Thread(() -> { throw new RuntimeException("unc"); }); u.setUncaughtExceptionHandler((th, e) -> caught[0] = e.getMessage()); u.start(); u.join(); b.append(caught[0]).append(' ');
        Thread d = new Thread(() -> LockSupport.park()); d.setDaemon(true); d.setName("dmn"); b.append(d.isDaemon()).append(d.getName()).append(d.getState()).append(t.getState()).append(t.isAlive()).append(' ');
        CompletableFuture<Integer> cf = CompletableFuture.supplyAsync(() -> 20).thenApply(x -> x + 1).thenCombine(CompletableFuture.completedFuture(21), Integer::sum); b.append(cf.join()).append(' ');
        ScheduledExecutorService ses = Executors.newSingleThreadScheduledExecutor(); long t0 = System.nanoTime(); ScheduledFuture<String> sf = ses.schedule(() -> "later", 5, TimeUnit.SECONDS); b.append(sf.get()).append((System.nanoTime() - t0) >= 5_000_000_000L).append(' '); ses.shutdownNow();
        AtomicInteger n = new AtomicInteger(); CountDownLatch cdl = new CountDownLatch(3); ExecutorService ex2 = Executors.newCachedThreadPool(); for (int i = 0; i < 3; i++) ex2.execute(() -> { n.incrementAndGet(); cdl.countDown(); }); cdl.await(); ex2.shutdown(); b.append(n.get()).append(' ');
        b.append(java.util.stream.IntStream.range(0, 100).parallel().sum()).append(' ');
        Semaphore sem = new Semaphore(1); sem.acquire(); b.append(sem.tryAcquire()); sem.release(); CyclicBarrier cb = new CyclicBarrier(2); Thread c2 = new Thread(() -> { try { cb.await(); } catch (Exception e) { } }); c2.start(); cb.await(); c2.join(); b.append(cb.getNumberWaiting());
        Exchanger<String> xc = new Exchanger<>(); String[] got = new String[1]; Thread x2 = new Thread(() -> { try { got[0] = xc.exchange("b"); } catch (InterruptedException e) { } }); x2.start(); b.append(xc.exchange("a")); x2.join(); b.append(got[0]);
        return b.toString();
    }
}
