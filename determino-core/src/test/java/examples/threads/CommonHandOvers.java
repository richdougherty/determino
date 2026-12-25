package examples.threads;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.Timer;
import java.util.TimerTask;
import java.util.Vector;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Exchanger;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Phaser;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.concurrent.locks.StampedLock;

/**
 * The usual ways for one thread to tell another that something plain is ready: a list and a field are filled, the other thread
 * is told, and only then does it use them. All of them are right, so nothing may be reported.
 */
public class CommonHandOvers {
    /** What is handed over, by nothing of its own that would make it safe. */
    private static final class Goods {
        final List<Integer> list = new ArrayList<>();
        int field;

        void fill() {
            list.add(7);
            field = 7;
        }

        String use() {
            return list + " " + field;
        }
    }

    private interface Tell {
        void run() throws Exception;
    }

    private interface Told {
        boolean get() throws Exception;
    }

    private record Channel(Tell tell, Told told) {}

    /** The channels of {@link #told}. */
    public static final String[] CHANNELS = {
        "volatile", "synchronized", "wait and notify", "ReentrantLock", "tryLock", "Condition", "ReadWriteLock",
        "StampedLock, optimistic", "Semaphore", "tryAcquire", "CountDownLatch", "getCount", "CyclicBarrier", "Phaser",
        "Exchanger", "ArrayBlockingQueue", "LinkedBlockingQueue", "LinkedBlockingQueue.take", "SynchronousQueue",
        "ConcurrentLinkedQueue", "PriorityBlockingQueue", "ConcurrentHashMap.get", "ConcurrentHashMap.computeIfAbsent",
        "ConcurrentSkipListMap", "CopyOnWriteArrayList", "synchronizedList", "Vector", "StringBuffer", "FutureTask.get",
        "FutureTask.isDone", "CompletableFuture.join", "CompletableFuture.getNow", "AtomicBoolean", "AtomicInteger's text",
        "AtomicReference.compareAndSet", "LongAdder", "interrupt", "park and unpark"
    };

    private volatile boolean flag;
    private boolean guarded;

    private Channel channel(String name) {
        Object monitor = new Object();
        Thread reader = Thread.currentThread();
        return switch (name) {
            case "volatile" -> new Channel(() -> flag = true, () -> flag);
            case "synchronized" ->
                new Channel(
                        () -> {
                            synchronized (monitor) {
                                guarded = true;
                            }
                        },
                        () -> {
                            synchronized (monitor) {
                                return guarded;
                            }
                        });
            case "wait and notify" ->
                new Channel(
                        () -> {
                            synchronized (monitor) {
                                guarded = true;
                                monitor.notifyAll();
                            }
                        },
                        () -> {
                            synchronized (monitor) {
                                while (!guarded) {
                                    monitor.wait();
                                }
                            }
                            return true;
                        });
            case "ReentrantLock", "tryLock" -> {
                ReentrantLock lock = new ReentrantLock();
                yield new Channel(
                        () -> {
                            lock.lock();
                            guarded = true;
                            lock.unlock();
                        },
                        () -> {
                            if (!name.equals("tryLock")) {
                                lock.lock();
                            } else if (!lock.tryLock()) {
                                return false;
                            }
                            boolean seen = guarded;
                            lock.unlock();
                            return seen;
                        });
            }
            case "Condition" -> {
                ReentrantLock lock = new ReentrantLock();
                Condition ready = lock.newCondition();
                yield new Channel(
                        () -> {
                            lock.lock();
                            guarded = true;
                            ready.signal();
                            lock.unlock();
                        },
                        () -> {
                            lock.lock();
                            while (!guarded) {
                                ready.await();
                            }
                            lock.unlock();
                            return true;
                        });
            }
            case "ReadWriteLock" -> {
                ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
                yield new Channel(
                        () -> {
                            lock.writeLock().lock();
                            guarded = true;
                            lock.writeLock().unlock();
                        },
                        () -> {
                            lock.readLock().lock();
                            boolean seen = guarded;
                            lock.readLock().unlock();
                            return seen;
                        });
            }
            case "StampedLock, optimistic" -> {
                StampedLock lock = new StampedLock();
                yield new Channel(
                        () -> {
                            long stamp = lock.writeLock();
                            guarded = true;
                            lock.unlockWrite(stamp);
                        },
                        () -> {
                            long stamp = lock.tryOptimisticRead();
                            boolean seen = guarded;
                            return stamp != 0 && lock.validate(stamp) && seen;
                        });
            }
            case "Semaphore", "tryAcquire" -> {
                Semaphore semaphore = new Semaphore(0);
                yield new Channel(semaphore::release, () -> {
                    if (name.equals("tryAcquire")) {
                        return semaphore.tryAcquire();
                    }
                    semaphore.acquire();
                    return true;
                });
            }
            case "CountDownLatch", "getCount" -> {
                CountDownLatch latch = new CountDownLatch(1);
                yield new Channel(latch::countDown, () -> {
                    if (name.equals("getCount")) {
                        return latch.getCount() == 0;
                    }
                    latch.await();
                    return true;
                });
            }
            case "CyclicBarrier" -> {
                CyclicBarrier barrier = new CyclicBarrier(2);
                yield new Channel(barrier::await, () -> barrier.await() >= 0);
            }
            case "Phaser" -> {
                Phaser phaser = new Phaser(1);
                yield new Channel(phaser::arrive, () -> phaser.awaitAdvance(0) == 1);
            }
            case "Exchanger" -> {
                Exchanger<String> exchanger = new Exchanger<>();
                yield new Channel(
                        () -> exchanger.exchange("ready"),
                        () -> exchanger.exchange("waiting").equals("ready"));
            }
            case "ArrayBlockingQueue" -> polled(new ArrayBlockingQueue<>(1));
            case "LinkedBlockingQueue" -> polled(new LinkedBlockingQueue<>());
            case "ConcurrentLinkedQueue" -> polled(new ConcurrentLinkedQueue<>());
            case "PriorityBlockingQueue" -> polled(new PriorityBlockingQueue<>());
            case "LinkedBlockingQueue.take" -> taken(new LinkedBlockingQueue<>());
            case "SynchronousQueue" -> taken(new SynchronousQueue<>());
            case "ConcurrentHashMap.get" -> {
                ConcurrentHashMap<String, Integer> map = new ConcurrentHashMap<>();
                yield new Channel(() -> map.put("ready", 1), () -> map.get("ready") != null);
            }
            case "ConcurrentHashMap.computeIfAbsent" -> {
                ConcurrentHashMap<String, Integer> map = new ConcurrentHashMap<>();
                yield new Channel(() -> map.computeIfAbsent("ready", k -> 1), () -> map.containsKey("ready"));
            }
            case "ConcurrentSkipListMap" -> {
                ConcurrentSkipListMap<String, Integer> map = new ConcurrentSkipListMap<>();
                yield new Channel(() -> map.put("ready", 1), () -> map.firstEntry() != null);
            }
            case "CopyOnWriteArrayList" -> listed(new CopyOnWriteArrayList<>());
            case "synchronizedList" -> listed(Collections.synchronizedList(new ArrayList<>()));
            case "Vector" -> listed(new Vector<>());
            case "StringBuffer" -> {
                StringBuffer text = new StringBuffer();
                yield new Channel(() -> text.append("ready"), () -> text.length() > 0);
            }
            case "FutureTask.get" -> {
                FutureTask<Boolean> task = new FutureTask<>(() -> true);
                yield new Channel(task::run, task::get);
            }
            case "FutureTask.isDone" -> {
                FutureTask<Boolean> task = new FutureTask<>(() -> true);
                yield new Channel(task::run, task::isDone);
            }
            case "CompletableFuture.join" -> {
                CompletableFuture<Boolean> future = new CompletableFuture<>();
                yield new Channel(() -> future.complete(true), future::join);
            }
            case "CompletableFuture.getNow" -> {
                CompletableFuture<Boolean> future = new CompletableFuture<>();
                yield new Channel(() -> future.complete(true), () -> future.getNow(false));
            }
            case "AtomicBoolean" -> {
                AtomicBoolean ready = new AtomicBoolean();
                yield new Channel(() -> ready.set(true), ready::get);
            }
            case "AtomicInteger's text" -> {
                AtomicInteger ready = new AtomicInteger();
                yield new Channel(ready::incrementAndGet, () -> ("" + ready).equals("1"));
            }
            case "AtomicReference.compareAndSet" -> {
                AtomicReference<String> state = new AtomicReference<>("filling");
                yield new Channel(() -> state.set("ready"), () -> state.compareAndSet("ready", "taken"));
            }
            case "LongAdder" -> {
                LongAdder adder = new LongAdder();
                yield new Channel(adder::increment, () -> adder.sum() == 1);
            }
            case "interrupt" -> new Channel(reader::interrupt, Thread::interrupted);
            case "park and unpark" ->
                new Channel(
                        () -> {
                            flag = true;
                            LockSupport.unpark(reader);
                        },
                        () -> {
                            while (!flag) {
                                LockSupport.park();
                            }
                            return true;
                        });
            case "nothing" -> new Channel(() -> guarded = true, () -> guarded);
            default -> throw new IllegalArgumentException(name);
        };
    }

    private static Channel polled(Queue<String> queue) {
        return new Channel(() -> queue.add("ready"), () -> queue.poll() != null);
    }

    private static Channel taken(BlockingQueue<String> queue) {
        return new Channel(() -> queue.put("ready"), () -> queue.take() != null);
    }

    private static Channel listed(List<String> list) {
        return new Channel(() -> list.add("ready"), () -> list.contains("ready"));
    }

    private static void run(Tell body) {
        try {
            body.run();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /** What the reader has of the goods once told through a channel; "-" if it looked before. */
    public static String told(String name) throws Exception {
        Goods goods = new Goods();
        Channel channel = new CommonHandOvers().channel(name);
        Thread writer = new Thread(() -> {
            goods.fill();
            run(channel.tell());
        });
        writer.start();
        String found = channel.told().get() ? goods.use() : "-";
        while (true) {
            try {
                writer.join();
                return found;
            } catch (InterruptedException e) {
                // The channel's, after the reader looked.
            }
        }
    }

    /** What starts, runs or ends threads, for {@link #ran}. */
    public static final String[] THREADS = {
        "start", "join", "isAlive", "getState", "startVirtualThread", "execute", "submit", "awaitTermination", "schedule",
        "supplyAsync", "thenAccept", "Timer", "uncaught exception"
    };

    /** What one thread has of the goods that another filled, before it started or as it ran. */
    public static String ran(String how) throws Exception {
        Goods goods = new Goods();
        String[] found = {"-"};
        switch (how) {
            case "start" -> {
                goods.fill();
                Thread t = new Thread(() -> found[0] = goods.use());
                t.start();
                t.join();
            }
            case "join", "isAlive", "getState" -> {
                Thread t = new Thread(goods::fill);
                t.start();
                if (how.equals("join")) {
                    t.join();
                }
                if (how.equals("getState") ? t.getState() == Thread.State.TERMINATED : !t.isAlive()) {
                    found[0] = goods.use();
                }
                t.join();
            }
            case "startVirtualThread" -> {
                Thread.startVirtualThread(goods::fill).join();
                found[0] = goods.use();
            }
            case "execute" -> {
                ExecutorService pool = Executors.newFixedThreadPool(1);
                CountDownLatch done = new CountDownLatch(1);
                goods.fill();
                pool.execute(() -> {
                    found[0] = goods.use();
                    done.countDown();
                });
                done.await();
                pool.shutdown();
            }
            case "submit" -> {
                ExecutorService pool = Executors.newFixedThreadPool(1);
                pool.submit(goods::fill).get();
                found[0] = goods.use();
                pool.shutdown();
            }
            case "awaitTermination" -> {
                ExecutorService pool = Executors.newFixedThreadPool(1);
                pool.execute(goods::fill);
                pool.shutdown();
                if (pool.awaitTermination(1, TimeUnit.MINUTES)) {
                    found[0] = goods.use();
                }
            }
            case "schedule" -> {
                ScheduledExecutorService pool = Executors.newScheduledThreadPool(1);
                pool.schedule(goods::fill, 1, TimeUnit.MILLISECONDS).get();
                found[0] = goods.use();
                pool.shutdown();
            }
            case "supplyAsync" -> found[0] = CompletableFuture.supplyAsync(() -> {
                        goods.fill();
                        return goods;
                    })
                    .join()
                    .use();
            case "thenAccept" -> {
                CompletableFuture<Goods> future = new CompletableFuture<>();
                CompletableFuture<Void> used = future.thenAccept(g -> found[0] = g.use());
                Thread t = new Thread(() -> {
                    goods.fill();
                    future.complete(goods);
                });
                t.start();
                used.join();
                t.join();
            }
            case "Timer" -> {
                Timer timer = new Timer();
                CountDownLatch done = new CountDownLatch(1);
                goods.fill();
                timer.schedule(
                        new TimerTask() {
                            @Override
                            public void run() {
                                found[0] = goods.use();
                                done.countDown();
                            }
                        },
                        1);
                done.await();
                timer.cancel();
            }
            case "uncaught exception" -> {
                Thread t = new Thread(() -> {
                    goods.fill();
                    throw new IllegalStateException();
                });
                t.setUncaughtExceptionHandler((thread, e) -> found[0] = goods.use());
                t.start();
                t.join();
            }
            default -> throw new IllegalArgumentException(how);
        }
        return found[0];
    }
}
