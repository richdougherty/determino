import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.IntStream;

/** More of the JDK, above all of java.util.concurrent; prints the same whatever the threads' order. */
public class Wider {
    static class Point implements Cloneable {
        int x = 1;
        long y = 1L << 40;
        String name = "p";

        Point copy() throws CloneNotSupportedException {
            return (Point) clone();
        }
    }

    static String caught(Runnable r) {
        try {
            r.run();
            return "nothing";
        } catch (RuntimeException e) {
            return e.toString();
        }
    }

    static void copies() throws Exception {
        Point p = new Point(), q = p.copy();
        q.x++;
        System.out.println(p.x + " " + q.x + " " + q.y + " " + q.name);
        int[] a = {1, 2, 3, 4, 5}, b = a.clone();
        System.arraycopy(a, 0, a, 1, 4);
        System.arraycopy(b, 1, b, 0, 4);
        System.out.println(Arrays.toString(a) + Arrays.toString(b));
        System.out.println(caught(() -> System.arraycopy(a, 3, b, 0, 3)));
        System.out.println(caught(() -> System.arraycopy(a, -1, b, 0, 3)));
        System.out.println(caught(() -> System.arraycopy(a, 0, new long[9], 0, 3)));
        System.out.println(caught(() -> System.arraycopy(new Object[2], 0, new String[2], 1, 2)));
        Object[] some = {"one", 2}, numbers = new Integer[2];
        System.out.println(caught(() -> System.arraycopy(some, 0, new String[2], 0, 2)));
        System.out.println(caught(() -> System.arraycopy(numbers, 0, new String[2], 0, 2)));
        numbers[1] = 3;
        System.out.println(caught(() -> System.arraycopy(numbers, 0, new String[2], 0, 2)));
        System.out.println(caught(() -> System.arraycopy(new Object[] {some}, 0, new int[1][], 0, 1)));
        System.out.println(caught(() -> System.arraycopy("text", 0, b, 0, 1)));
        System.out.println(caught(() -> System.arraycopy(a, 0, b, 0, -1)));
    }

    static void pools() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<Integer>> all = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            int n = i;
            all.add(pool.submit(() -> n * n));
        }
        int sum = 0;
        for (Future<Integer> f : all) {
            sum += f.get();
        }
        Future<Object> wrong = pool.submit(() -> { throw new IllegalStateException("in the pool"); });
        String why = "";
        try {
            wrong.get();
        } catch (java.util.concurrent.ExecutionException e) {
            why = e.getCause().toString();
        }
        CompletableFuture<String> c = CompletableFuture.supplyAsync(() -> 20, pool).thenApply(v -> v + 1)
            .thenCombine(CompletableFuture.supplyAsync(() -> "x", pool), (v, s) -> s + v);
        System.out.println(sum + " " + why + " " + c.get());
        pool.shutdown();
    }

    static void queues() throws Exception {
        BlockingQueue<Integer> small = new ArrayBlockingQueue<>(1);
        ConcurrentLinkedQueue<Integer> linked = new ConcurrentLinkedQueue<>();
        AtomicReference<String> last = new AtomicReference<>("none");
        AtomicBoolean once = new AtomicBoolean();
        AtomicIntegerArray cells = new AtomicIntegerArray(2);
        Semaphore two = new Semaphore(2);
        CyclicBarrier meet = new CyclicBarrier(3);
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        int[] firsts = new int[1];
        Thread[] threads = new Thread[2];
        for (int t = 0; t < 2; t++) {
            threads[t] = new Thread(() -> {
                try {
                    for (int i = 1; i <= 3; i++) {
                        small.put(i);
                        linked.add(i);
                        cells.addAndGet(i % 2, i);
                        two.acquire();
                        two.release();
                        lock.readLock().lock();
                        lock.readLock().unlock();
                    }
                    if (once.compareAndSet(false, true)) {
                        lock.writeLock().lock();
                        firsts[0]++;
                        lock.writeLock().unlock();
                    }
                    last.set("done");
                    meet.await();
                } catch (Exception e) {
                    System.out.println(e);
                }
            });
            threads[t].start();
        }
        int sum = 0;
        for (int i = 0; i < 6; i++) {
            sum += small.take();
        }
        meet.await();
        System.out.println(sum + " " + linked.size() + " " + last + " " + cells + " " + firsts[0] + " " + two.availablePermits());
    }

    static void interrupts() throws Exception {
        Object monitor = new Object();
        FutureTask<String> waits = new FutureTask<>(() -> {
            synchronized (monitor) {
                try {
                    monitor.wait();
                    return "woken";
                } catch (InterruptedException e) {
                    return "interrupted " + Thread.currentThread().isInterrupted();
                }
            }
        });
        FutureTask<String> takes = new FutureTask<>(() -> {
            try {
                return "took " + new ArrayBlockingQueue<Integer>(1).take();
            } catch (InterruptedException e) {
                return "interrupted";
            }
        });
        Thread a = new Thread(waits), b = new Thread(takes);
        a.start();
        b.start();
        a.interrupt();
        b.interrupt();
        System.out.println(waits.get() + ", " + takes.get());
    }

    public static void main(String[] args) throws Exception {
        copies();
        System.out.println(IntStream.range(0, 10).filter(i -> i % 3 == 0).mapToObj(i -> "s" + i).toList());
        System.out.println("Straße, naïve".toUpperCase());
        queues();
        interrupts();
        pools();
        Thread t = new Thread(() -> { throw new IllegalStateException("nobody takes it"); }, "named");
        t.setUncaughtExceptionHandler((who, e) -> System.out.println(who.getName() + ": " + e));
        t.start();
        t.join();
        System.out.println("end " + t.isAlive() + " " + t.getState());
    }
}
