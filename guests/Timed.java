import java.time.Instant;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.*;

/** Everything of the JDK's that waits for so long and no longer: what it answers, never how long it took. */
public class Timed {
    static void say(String what, Object answer) {
        System.out.println(what + ": " + answer);
    }

    static boolean atLeast(long ms, long from) {
        return System.nanoTime() - from >= ms * 1_000_000;
    }

    public static void main(String[] args) throws Exception {
        long start = System.nanoTime();
        Thread.sleep(5);
        say("slept", atLeast(5, start));
        TimeUnit.MICROSECONDS.sleep(1500);
        say("slept again", atLeast(6, start));

        Object monitor = new Object();
        synchronized (monitor) {
            start = System.nanoTime();
            monitor.wait(3);
            say("nobody notified", atLeast(3, start));
        }
        start = System.nanoTime();
        LockSupport.parkNanos(2_000_000);
        say("parked", atLeast(0, start));
        LockSupport.parkUntil(System.currentTimeMillis() + 2);
        LockSupport.parkUntil(1);
        LockSupport.parkNanos(-1);

        ReentrantLock lock = new ReentrantLock();
        Condition condition = lock.newCondition();
        lock.lock();
        say("a condition", condition.await(2, TimeUnit.MILLISECONDS));
        say("a condition's rest", condition.awaitNanos(1000) <= 0);
        Thread other = new Thread(() -> {
            try {
                say("tryLock", lock.tryLock(3, TimeUnit.MILLISECONDS));
            } catch (InterruptedException e) {
                say("tryLock", e);
            }
        });
        other.start();
        other.join();
        lock.unlock();

        say("poll", new LinkedBlockingQueue<String>().poll(2, TimeUnit.MILLISECONDS));
        say("offer", new SynchronousQueue<String>().offer("x", 2, TimeUnit.MILLISECONDS));
        say("tryAcquire", new Semaphore(0).tryAcquire(2, TimeUnit.MILLISECONDS));
        say("a latch", new CountDownLatch(1).await(2, TimeUnit.MILLISECONDS));
        try {
            new CompletableFuture<String>().get(2, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            say("get", e);
        }

        Thread waiter = new Thread(() -> LockSupport.park());
        waiter.start();
        waiter.join(2);
        say("joined in time", !waiter.isAlive());
        LockSupport.unpark(waiter);
        waiter.join(1_000_000);
        say("joined in the end", !waiter.isAlive());

        Thread sleeper = new Thread(() -> {
            try {
                Thread.sleep(1_000_000);
                say("sleeper", "woke by itself");
            } catch (InterruptedException e) {
                say("sleeper", e + " " + Thread.currentThread().isInterrupted());
            }
        });
        sleeper.start();
        sleeper.interrupt();
        sleeper.join();

        ScheduledExecutorService pool = Executors.newScheduledThreadPool(2);
        ScheduledFuture<String> later = pool.schedule(() -> "later", 4, TimeUnit.MILLISECONDS);
        AtomicInteger turns = new AtomicInteger();
        CountDownLatch three = new CountDownLatch(3);
        ScheduledFuture<?> each = pool.scheduleAtFixedRate(() -> {
            turns.incrementAndGet();
            three.countDown();
        }, 1, 1, TimeUnit.MILLISECONDS);
        three.await();
        each.cancel(false);
        say("scheduled", later.get() + " " + (turns.get() >= 3));
        pool.shutdown();
        say("terminated", pool.awaitTermination(1000, TimeUnit.SECONDS));

        Instant one = Instant.now();
        Thread.sleep(2);
        say("instants", one.isBefore(Instant.now()));
    }
}
