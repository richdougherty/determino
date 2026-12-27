import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/** Virtual threads, on two carriers; the output is the same in every order. */
public class Carried {
    static int plain;
    static int locked;
    static final ThreadLocal<String> LOCAL = ThreadLocal.withInitial(() -> "its own");

    static class Bad {
        static final int V = 1 / Integer.parseInt("0");
    }

    static synchronized void adds() {
        plain++;
    }

    static List<String> trace(Thread t) {
        List<String> names = new ArrayList<>();
        for (StackTraceElement e : t.getStackTrace()) {
            names.add(e.getClassName().replaceAll(".*\\.", "") + "." + e.getMethodName());
        }
        return names;
    }

    static void in(Thread t, Thread.State state) throws InterruptedException {
        while (t.getState() != state) {
            Thread.sleep(1);
        }
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("jdk.virtualThreadScheduler.parallelism", "2");
        ReentrantLock lock = new ReentrantLock();
        List<Thread> all = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            all.add(Thread.ofVirtual().start(() -> {
                for (int j = 0; j < 3; j++) {
                    adds();
                    Thread.yield();
                    lock.lock();
                    try {
                        locked++;
                        Thread.yield();
                    } finally {
                        lock.unlock();
                    }
                }
            }));
        }
        for (Thread t : all) {
            t.join();
        }
        System.out.println(plain + " " + locked);

        try (var e = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Integer>> fs = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                int n = i;
                fs.add(e.submit(() -> {
                    Thread.sleep(7 - n);
                    return n * n;
                }));
            }
            int sum = 0;
            for (Future<Integer> f : fs) {
                sum += f.get();
            }
            System.out.println(sum);
        }

        LinkedBlockingQueue<Integer> queue = new LinkedBlockingQueue<>(1);
        Thread puts = Thread.startVirtualThread(() -> {
            try {
                for (int i = 0; i < 5; i++) {
                    queue.put(i);
                }
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        });
        List<Integer> got = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            got.add(queue.take());
        }
        puts.join();
        System.out.println(got);

        // What it is.
        Thread named = Thread.ofVirtual().name("v").unstarted(() -> {
            Thread t = Thread.currentThread();
            LOCAL.set("set");
            System.out.println(t.getName() + " " + t.isVirtual() + " " + t.isDaemon() + " " + t.getPriority() + " "
                + t.getThreadGroup().getName() + " " + t.getState() + " " + LOCAL.get());
            StackTraceElement[] trace = new Throwable().getStackTrace();
            System.out.println(trace[trace.length - 1] + " " + trace(t));
            List<String> walked = StackWalker.getInstance().walk(s -> s.map(f -> f.getMethodName()).toList());
            System.out.println(walked);
        });
        System.out.println(named.getState() + " " + named.isAlive());
        named.start();
        named.join();
        System.out.println(named.getState() + " " + named.isAlive() + " " + LOCAL.get() + " " + trace(named));

        // An interrupt, of each kind of wait.
        Object monitor = new Object();
        List<String> ends = Collections.synchronizedList(new ArrayList<>());
        Thread sleeps = Thread.startVirtualThread(() -> {
            try {
                Thread.sleep(1_000_000);
            } catch (InterruptedException e) {
                ends.add(e.getMessage() + " " + Thread.currentThread().isInterrupted());
            }
        });
        in(sleeps, Thread.State.TIMED_WAITING);
        System.out.println(trace(sleeps));
        sleeps.interrupt();
        sleeps.join();
        Thread waits = Thread.startVirtualThread(() -> {
            synchronized (monitor) {
                try {
                    monitor.wait();
                } catch (InterruptedException e) {
                    ends.add(e.getMessage() + " " + Thread.currentThread().isInterrupted());
                }
            }
        });
        in(waits, Thread.State.WAITING);
        waits.interrupt();
        waits.join();
        Thread parks = Thread.startVirtualThread(() -> {
            LockSupport.park();
            ends.add("parked " + Thread.interrupted());
            LockSupport.parkNanos(1_000_000);
            ends.add("in time " + Thread.interrupted());
        });
        in(parks, Thread.State.WAITING);
        System.out.println(trace(parks));
        parks.interrupt();
        parks.join();
        System.out.println(ends);

        // With a monitor held it keeps its carrier, in OpenJDK 21; it goes on all the same.
        CountDownLatch inside = new CountDownLatch(1);
        Semaphore goes = new Semaphore(0);
        Thread holds = Thread.startVirtualThread(() -> {
            synchronized (monitor) {
                inside.countDown();
                goes.acquireUninterruptibly();
            }
        });
        inside.await();
        in(holds, Thread.State.WAITING);
        System.out.println(trace(holds));
        Thread blocked = Thread.startVirtualThread(() -> {
            synchronized (monitor) {
                System.out.println("has the monitor");
            }
        });
        in(blocked, Thread.State.BLOCKED);
        goes.release();
        blocked.join();

        // What a virtual thread throws and nobody takes.
        Thread throwing = Thread.ofVirtual().uncaughtExceptionHandler((t, e) -> System.out.println(e)).start(() -> {
            System.out.println(Bad.V);
        });
        throwing.join();
        System.out.println(CompletableFuture.supplyAsync(() -> 7, Thread::startVirtualThread).thenApply(x -> x + 1).get());
        System.out.println(Thread.getAllStackTraces().keySet().stream().anyMatch(Thread::isVirtual));
    }
}
