package examples.jdk;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.concurrent.locks.StampedLock;

/** An everyday use of each class of java.util.concurrent that blocks or starts threads: the one its argument names. */
public class BlockingClasses {
    private static final Map<String, Callable<Object>> USES = new TreeMap<>();

    static {
        USES.put("CountDownLatch", () -> {
            CountDownLatch l = new CountDownLatch(1);
            Thread.ofPlatform().start(l::countDown);
            l.await();
            return l.getCount();
        });
        USES.put("CyclicBarrier", () -> {
            CyclicBarrier b = new CyclicBarrier(2);
            Thread t = Thread.ofPlatform().start(() -> quietly(b::await));
            b.await();
            t.join();
            return b.getNumberWaiting();
        });
        USES.put("Semaphore", () -> {
            Semaphore s = new Semaphore(0);
            Thread.ofPlatform().start(s::release);
            s.acquire();
            return s.availablePermits();
        });
        USES.put("Phaser", () -> {
            Phaser p = new Phaser(2);
            Thread t = Thread.ofPlatform().start(p::arriveAndAwaitAdvance);
            p.arriveAndAwaitAdvance();
            t.join();
            return p.getPhase();
        });
        USES.put("Exchanger", () -> {
            Exchanger<String> e = new Exchanger<>();
            Thread t = Thread.ofPlatform().start(() -> quietly(() -> e.exchange("theirs")));
            String got = e.exchange("mine");
            t.join();
            return got;
        });
        USES.put("FutureTask", () -> {
            FutureTask<String> f = new FutureTask<>(() -> "done");
            Thread.ofPlatform().start(f);
            return f.get();
        });
        USES.put("CompletableFuture", () -> CompletableFuture.supplyAsync(() -> 20).thenApply(x -> x + 1).get());
        USES.put("ForkJoinPool", () -> closing(new ForkJoinPool(2), p -> p.submit(() -> "done").get()));
        USES.put("ForkJoinTask", () -> ForkJoinTask.adapt(() -> "done").fork().get());
        USES.put("RecursiveTask", () -> new Sum(4).invoke());
        USES.put("RecursiveAction", () -> {
            int[] ran = new int[1];
            new RecursiveAction() {
                @Override
                protected void compute() {
                    ran[0]++;
                }
            }.fork().join();
            return ran[0];
        });
        USES.put("CountedCompleter", () -> {
            int[] ran = new int[1];
            new CountedCompleter<Void>() {
                @Override
                public void compute() {
                    ran[0]++;
                    tryComplete();
                }
            }.fork().join();
            return ran[0];
        });
        USES.put("ThreadPoolExecutor", () -> closing(
                new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>()),
                p -> p.submit(() -> "done").get()));
        USES.put("ScheduledThreadPoolExecutor", () -> closing(
                new ScheduledThreadPoolExecutor(1),
                p -> p.schedule(() -> "done", 5, TimeUnit.MILLISECONDS).get()));
        USES.put("Executors", () -> closing(Executors.newFixedThreadPool(2), p -> p.submit(() -> "done").get()));
        USES.put("ExecutorCompletionService", () -> {
            ExecutorCompletionService<String> s =
                    new ExecutorCompletionService<>(r -> Thread.ofPlatform().start(r));
            s.submit(() -> "done");
            return s.take().get();
        });
        USES.put("AbstractExecutorService", () -> closing(new Direct(), p -> p.submit(() -> "done").get()));
        USES.put("SynchronousQueue", () -> handOver(new SynchronousQueue<>()));
        USES.put("LinkedTransferQueue", () -> handOver(new LinkedTransferQueue<>()));
        USES.put("ArrayBlockingQueue", () -> handOver(new ArrayBlockingQueue<>(1)));
        USES.put("LinkedBlockingQueue", () -> handOver(new LinkedBlockingQueue<>()));
        USES.put("LinkedBlockingDeque", () -> handOver(new LinkedBlockingDeque<>()));
        USES.put("PriorityBlockingQueue", () -> handOver(new PriorityBlockingQueue<>()));
        USES.put("DelayQueue", () -> {
            DelayQueue<Soon> q = new DelayQueue<>();
            Thread.ofPlatform().start(() -> q.put(new Soon(System.nanoTime() + 1_000_000)));
            return q.take().getDelay(TimeUnit.NANOSECONDS) <= 0;
        });
        USES.put("SubmissionPublisher", () -> {
            SubmissionPublisher<String> p = new SubmissionPublisher<>();
            CompletableFuture<Void> all = p.consume(x -> {});
            p.submit("a");
            p.close();
            return all.get();
        });
        USES.put("locks.ReentrantLock", () -> {
            ReentrantLock l = new ReentrantLock();
            var c = l.newCondition();
            boolean[] set = new boolean[1];
            l.lock();
            Thread.ofPlatform().start(() -> {
                l.lock();
                set[0] = true;
                c.signal();
                l.unlock();
            });
            while (!set[0]) {
                c.await();
            }
            l.unlock();
            return l.isLocked();
        });
        USES.put("locks.ReentrantReadWriteLock", () -> {
            ReentrantReadWriteLock l = new ReentrantReadWriteLock();
            l.writeLock().lock();
            Thread t = Thread.ofPlatform().start(() -> {
                l.readLock().lock();
                l.readLock().unlock();
            });
            l.writeLock().unlock();
            t.join();
            return l.getReadLockCount();
        });
        USES.put("locks.StampedLock", () -> {
            StampedLock l = new StampedLock();
            long w = l.writeLock();
            Thread t = Thread.ofPlatform().start(() -> l.unlockRead(l.readLock()));
            l.unlockWrite(w);
            t.join();
            return l.isWriteLocked();
        });
        USES.put("locks.LockSupport", () -> {
            Thread me = Thread.currentThread();
            boolean[] set = new boolean[1];
            Thread t = Thread.ofPlatform().start(() -> LockSupport.unpark(me));
            LockSupport.park();
            t.join();
            return set[0];
        });
    }

    public static List<String> names() {
        return List.copyOf(USES.keySet());
    }

    public static void main(String[] args) throws Exception {
        System.out.println(USES.get(args[0]).call());
    }

    private static Object handOver(BlockingQueue<Integer> q) throws InterruptedException {
        Thread.ofPlatform().start(() -> quietly(() -> {
            q.put(1);
            return null;
        }));
        return q.take();
    }

    private static <E extends ExecutorService> Object closing(E pool, Use<E> use) throws Exception {
        try {
            return use.of(pool);
        } finally {
            pool.shutdown();
            pool.awaitTermination(1, TimeUnit.SECONDS);
        }
    }

    private static void quietly(Callable<?> c) {
        try {
            c.call();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    interface Use<E> {
        Object of(E pool) throws Exception;
    }

    static final class Sum extends RecursiveTask<Integer> {
        private final int n;

        Sum(int n) {
            this.n = n;
        }

        @Override
        protected Integer compute() {
            if (n < 2) {
                return n;
            }
            ForkJoinTask<Integer> rest = new Sum(n - 1).fork();
            return n + rest.join();
        }
    }

    /** Runs each task as it is given it. */
    static final class Direct extends AbstractExecutorService {
        private boolean shut;

        @Override
        public void execute(Runnable r) {
            r.run();
        }

        @Override
        public void shutdown() {
            shut = true;
        }

        @Override
        public List<Runnable> shutdownNow() {
            shut = true;
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return shut;
        }

        @Override
        public boolean isTerminated() {
            return shut;
        }

        @Override
        public boolean awaitTermination(long time, TimeUnit unit) {
            return shut;
        }
    }

    record Soon(long at) implements Delayed {
        @Override
        public long getDelay(TimeUnit unit) {
            return unit.convert(at - System.nanoTime(), TimeUnit.NANOSECONDS);
        }

        @Override
        public int compareTo(Delayed other) {
            return Long.compare(at, ((Soon) other).at);
        }
    }
}
