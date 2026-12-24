package examples.jdk;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.*;
import java.util.function.Consumer;

/** A map handed from one thread to another through each of the JDK's ways that promise the first happens before the second. */
public class HandOvers {
    private interface Give {
        void give(Object o) throws Exception;
    }

    private interface Take {
        Object take() throws Exception;
    }

    private record Way(Give give, Take take) {}

    /** For the way that is a thread's end: whether that has been seen. */
    private static CountDownLatch gate;

    private static final Map<String, Callable<Way>> WAYS = new LinkedHashMap<>();

    private static void queue(String name, Callable<BlockingQueue<Object>> make) {
        WAYS.put(name, () -> {
            BlockingQueue<Object> q = make.call();
            return new Way(q::put, q::take);
        });
        WAYS.put(name + " poll", () -> {
            BlockingQueue<Object> q = make.call();
            return new Way(o -> q.offer(o, 1, TimeUnit.HOURS), () -> q.poll(1, TimeUnit.HOURS));
        });
    }

    private static Object until(Callable<Object> c) throws Exception {
        for (Object o; ; Thread.onSpinWait()) {
            if ((o = c.call()) != null) {
                return o;
            }
        }
    }

    static {
        queue("ArrayBlockingQueue", () -> new ArrayBlockingQueue<>(1));
        queue("LinkedBlockingQueue", LinkedBlockingQueue::new);
        queue("LinkedBlockingDeque", LinkedBlockingDeque::new);
        queue("SynchronousQueue", SynchronousQueue::new);
        queue("fair SynchronousQueue", () -> new SynchronousQueue<>(true));
        queue("LinkedTransferQueue", LinkedTransferQueue::new);
        queue("PriorityBlockingQueue", PriorityBlockingQueue::new);
        WAYS.put("LinkedTransferQueue transfer", () -> {
            LinkedTransferQueue<Object> q = new LinkedTransferQueue<>();
            return new Way(q::transfer, q::take);
        });
        WAYS.put("ConcurrentLinkedQueue", () -> {
            ConcurrentLinkedQueue<Object> q = new ConcurrentLinkedQueue<>();
            return new Way(q::add, () -> until(q::poll));
        });
        WAYS.put("ConcurrentLinkedDeque", () -> {
            ConcurrentLinkedDeque<Object> q = new ConcurrentLinkedDeque<>();
            return new Way(q::push, () -> until(q::pollLast));
        });
        WAYS.put("ConcurrentHashMap", () -> {
            ConcurrentHashMap<Integer, Object> m = new ConcurrentHashMap<>();
            return new Way(o -> m.put(1, o), () -> until(() -> m.get(1)));
        });
        WAYS.put("ConcurrentSkipListMap", () -> {
            ConcurrentSkipListMap<Integer, Object> m = new ConcurrentSkipListMap<>();
            return new Way(o -> m.put(1, o), () -> until(() -> m.get(1)));
        });
        WAYS.put("CopyOnWriteArrayList", () -> {
            CopyOnWriteArrayList<Object> l = new CopyOnWriteArrayList<>();
            return new Way(l::add, () -> until(() -> l.isEmpty() ? null : l.get(0)));
        });
        WAYS.put("Exchanger", () -> {
            Exchanger<Object> x = new Exchanger<>();
            return new Way(x::exchange, () -> x.exchange("nothing"));
        });
        WAYS.put("CompletableFuture get", () -> {
            CompletableFuture<Object> f = new CompletableFuture<>();
            return new Way(f::complete, f::get);
        });
        WAYS.put("CompletableFuture getNow", () -> {
            CompletableFuture<Object> f = new CompletableFuture<>();
            return new Way(f::complete, () -> until(() -> f.getNow(null)));
        });
        WAYS.put("CompletableFuture thenApply", () -> {
            CompletableFuture<Object> f = new CompletableFuture<>();
            CompletableFuture<Object> g = f.thenApplyAsync(o -> o, Runnable::run);
            return new Way(f::complete, g::join);
        });
        WAYS.put("FutureTask", () -> {
            Object[] box = {null};
            FutureTask<Object> f = new FutureTask<>(() -> box[0]);
            return new Way(
                    o -> {
                        box[0] = o;
                        f.run();
                    },
                    f::get);
        });
        WAYS.put("CountDownLatch", () -> boxed(new CountDownLatch(1), CountDownLatch::countDown, CountDownLatch::await));
        WAYS.put("Semaphore", () -> boxed(new Semaphore(0), Semaphore::release, Semaphore::acquire));
        WAYS.put("Phaser", () -> boxed(new Phaser(1), Phaser::arrive, p -> p.awaitAdvance(0)));
        WAYS.put("CyclicBarrier", () -> boxed(new CyclicBarrier(2), CyclicBarrier::await, CyclicBarrier::await));
        WAYS.put("ReentrantLock", () -> locked(new ReentrantLock()));
        WAYS.put("write lock", () -> locked(new ReentrantReadWriteLock().writeLock()));
        WAYS.put("StampedLock", () -> locked(new StampedLock().asWriteLock()));
        WAYS.put("LockSupport", () -> {
            Thread taker = Thread.currentThread();
            AtomicReference<Object> r = new AtomicReference<>();
            return new Way(
                    o -> {
                        r.set(o);
                        LockSupport.unpark(taker);
                    },
                    () -> {
                        while (r.get() == null) {
                            LockSupport.park();
                        }
                        return r.get();
                    });
        });
        WAYS.put("AtomicReference", () -> {
            AtomicReference<Object> r = new AtomicReference<>();
            return new Way(o -> r.compareAndSet(null, o), () -> until(r::getAcquire));
        });
        WAYS.put("AtomicStampedReference", () -> {
            AtomicStampedReference<Object> r = new AtomicStampedReference<>(null, 0);
            return new Way(o -> r.compareAndSet(null, o, 0, 1), () -> until(r::getReference));
        });
        WAYS.put("AtomicReferenceArray", () -> {
            AtomicReferenceArray<Object> r = new AtomicReferenceArray<>(1);
            return new Way(o -> r.lazySet(0, o), () -> until(() -> r.get(0)));
        });
        WAYS.put("Thread's end", () -> {
            Object[] box = {null};
            return new Way(
                    o -> {
                        Thread t = new Thread(() -> box[0] = o);
                        t.start();
                        t.join();
                        gate.countDown();
                    },
                    () -> {
                        gate.await();
                        return box[0];
                    });
        });
        WAYS.put("ThreadPoolExecutor", () -> pool(Executors.newFixedThreadPool(1)));
        WAYS.put("ScheduledThreadPoolExecutor", () -> pool(Executors.newSingleThreadScheduledExecutor()));
        WAYS.put("ForkJoinPool", () -> pool(new ForkJoinPool(1)));
        WAYS.put("a system property", () -> boxed(
                "hand.over", key -> System.setProperty(key, "done"), key -> until(() -> System.getProperty(key))));
        closed("ThreadPoolExecutor", () -> Executors.newFixedThreadPool(1));
        closed("ForkJoinPool", () -> new ForkJoinPool(1));
        closed("a virtual thread per task", Executors::newVirtualThreadPerTaskExecutor);
        closed("a thread per task", () -> Executors.newThreadPerTaskExecutor(Thread::new));
        WAYS.put("SubmissionPublisher", () -> {
            SubmissionPublisher<Object> p = new SubmissionPublisher<>(Runnable::run, 4);
            CompletableFuture<Object> got = new CompletableFuture<>();
            p.consume(got::complete);
            return new Way(p::submit, got::get);
        });
    }

    private interface On<T> {
        void on(T t) throws Exception;
    }

    private static <T> Way boxed(T t, On<T> give, On<T> take) {
        Object[] box = {null};
        return new Way(
                o -> {
                    box[0] = o;
                    give.on(t);
                },
                () -> {
                    take.on(t);
                    return box[0];
                });
    }

    private static Way locked(Lock l) {
        Object[] box = {null};
        return new Way(
                o -> {
                    l.lock();
                    try {
                        box[0] = o;
                    } finally {
                        l.unlock();
                    }
                },
                () -> until(() -> {
                    l.lock();
                    try {
                        return box[0];
                    } finally {
                        l.unlock();
                    }
                }));
    }

    /** What the pool's thread put is taken by whoever gets the future. */
    private static Way pool(ExecutorService e) {
        CompletableFuture<Future<Object>> f = new CompletableFuture<>();
        return new Way(o -> f.complete(e.submit(() -> touched(o))), () -> {
            Object o = f.get().get();
            e.shutdown();
            return o;
        });
    }

    /** What the executor's task did is seen by whoever closes it, or finds it terminated: they need no future. */
    private static void closed(String name, Callable<ExecutorService> make) {
        WAYS.put(name + ", closed", () -> pool(make.call(), ExecutorService::close));
        WAYS.put(name + ", terminated", () -> pool(make.call(), e -> {
            e.shutdown();
            until(() -> e.isTerminated() ? e : null);
        }));
    }

    private static Way pool(ExecutorService e, On<ExecutorService> end) {
        CompletableFuture<Object> given = new CompletableFuture<>();
        return new Way(
                o -> {
                    e.execute(() -> touched(o));
                    given.complete(o);
                },
                () -> {
                    Object o = given.get();
                    end.on(e);
                    return o;
                });
    }

    @SuppressWarnings("unchecked")
    private static Object touched(Object o) {
        ((Map<Integer, Integer>) o).put(2, 2);
        return o;
    }

    /** What goes through a collection with the program's code, which meets the map if it was put in time. */
    private static final Map<String, Consumer<Object>> THROUGH = new LinkedHashMap<>();

    @SuppressWarnings("unchecked")
    private static void through(String name, Consumer<Map<Integer, Object>> how) {
        THROUGH.put(name, m -> how.accept((Map<Integer, Object>) m));
    }

    static {
        through("forEach", m -> m.forEach((k, v) -> meet(v)));
        through("values().forEach", m -> m.values().forEach(HandOvers::meet));
        through("for", m -> {
            for (Object v : m.values()) {
                meet(v);
            }
        });
        through("replaceAll", m -> m.replaceAll((k, v) -> {
            meet(v);
            return v;
        }));
        through("stream", m -> m.values().stream().forEach(HandOvers::meet));
    }

    private static volatile int met;

    private static void meet(Object v) {
        met++; // A step, at which the other thread may put.
        if (v instanceof OrderedMap m) {
            m.put(3, 3);
        }
    }

    public static List<String> through() {
        return List.copyOf(THROUGH.keySet());
    }

    /** One thread goes through a map, of the class {@code kind} names, while another puts a HashMap in it. */
    public static String throughWhile(String kind, String how) throws InterruptedException {
        Map<Integer, Object> all = kind.equals("ConcurrentHashMap") ? new ConcurrentHashMap<>() : new ConcurrentSkipListMap<>();
        all.put(1, "first");
        Thread t = new Thread(() -> {
            OrderedMap m = new OrderedMap();
            m.put(1, 1);
            all.put(2, m);
        });
        t.start();
        THROUGH.get(how).accept(all);
        t.join();
        return "" + ((Map<?, ?>) all.get(2)).size();
    }

    public static List<String> names() {
        return List.copyOf(WAYS.keySet());
    }

    @SuppressWarnings("unchecked")
    public static String run(String name) throws Exception {
        gate = new CountDownLatch(1);
        Way way = WAYS.get(name).call();
        Thread t = new Thread(() -> {
            OrderedMap m = new OrderedMap();
            m.put(1, 1);
            try {
                way.give().give(m);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        t.start();
        Map<Integer, Integer> m = (Map<Integer, Integer>) way.take().take();
        m.put(3, 3);
        t.join();
        return "" + m.size();
    }

    /** A HashMap that a PriorityBlockingQueue takes too. */
    private static class OrderedMap extends HashMap<Integer, Integer> implements Comparable<Object> {
        @Override
        public int compareTo(Object o) {
            return 0;
        }
    }
}
