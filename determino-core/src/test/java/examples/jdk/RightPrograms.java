package examples.jdk;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.*;
import java.util.stream.*;

/**
 * Everyday uses of the JDK's concurrency, each right: whatever the schedule, it ends, and with one result. Any other outcome
 * is a mistake of determino's.
 */
public final class RightPrograms {
    private RightPrograms() {}

    public static final List<String> NAMES = List.of(
            "stamped",
            "rw",
            "cond",
            "condTimed",
            "tryLock",
            "tryLockSpin",
            "tryLockSpinBare",
            "sem",
            "barrier",
            "barrierAction",
            "phaser",
            "exchanger",
            "exchangerTimed",
            "transfer",
            "delayQ",
            "sched",
            "schedDelay",
            "pool3",
            "reject",
            "poolTimeout",
            "cancel",
            "cfAny",
            "cfTimeout",
            "cfExc",
            "cfList",
            "cfCombine",
            "virtualMany",
            "virtualLock",
            "virtualSync",
            "publisher",
            "cslm",
            "chmCompute",
            "chmResize",
            "chmList",
            "chmReduce",
            "collectPar",
            "collectPar2",
            "sortPar",
            "waitNotify",
            "waitTimed",
            "park",
            "spinVol",
            "spinCas",
            "ticket",
            "backoff",
            "countingSpin",
            "pollLoop",
            "treiber",
            "adder",
            "accum",
            "logger",
            "format",
            "random",
            "uuid",
            "threadLocal",
            "cow",
            "deque",
            "syncList",
            "timerTwo",
            "interruptSleep",
            "daemonQ",
            "lazyHolder",
            "dcl");

    private static void both(Runnable... rs) throws Exception {
        List<Thread> ts = new ArrayList<>();
        for (Runnable r : rs) {
            Thread t = new Thread(r);
            ts.add(t);
            t.start();
        }
        for (Thread t : ts) {
            t.join();
        }
    }

    private static final class Holder {
        static final List<Integer> X = new ArrayList<>();
    }

    private static final class Lazily {
        private volatile List<Integer> v;

        List<Integer> get() {
            List<Integer> x = v;
            if (x == null) {
                synchronized (this) {
                    x = v;
                    if (x == null) {
                        x = new ArrayList<>();
                        x.add(1);
                        v = x;
                    }
                }
            }
            x.size();
            return x;
        }
    }

    public static String run(String name) throws Exception {
        return String.valueOf(result(name));
    }

    private static Object result(String name) throws Exception {
        switch (name) {
            case "stamped" -> {
                var l = new StampedLock();
                int[] x = {0};
                both(
                        () -> {
                            long s = l.writeLock();
                            x[0]++;
                            l.unlockWrite(s);
                        },
                        () -> {
                            long s = l.tryOptimisticRead();
                            if (!l.validate(s)) {
                                s = l.readLock();
                                l.unlockRead(s);
                            }
                            s = l.writeLock();
                            x[0]++;
                            l.unlockWrite(s);
                        });
                return x[0];
            }
            case "rw" -> {
                var l = new ReentrantReadWriteLock();
                List<Integer> x = new ArrayList<>();
                both(
                        () -> {
                            l.writeLock().lock();
                            try {
                                x.add(1);
                                l.readLock().lock();
                            } finally {
                                l.writeLock().unlock();
                            }
                            x.size();
                            l.readLock().unlock();
                        },
                        () -> {
                            l.writeLock().lock();
                            try {
                                x.add(1);
                            } finally {
                                l.writeLock().unlock();
                            }
                        });
                return x.size();
            }
            case "cond" -> {
                var l = new ReentrantLock();
                var c = l.newCondition();
                List<Integer> x = new ArrayList<>();
                both(
                        () -> {
                            l.lock();
                            try {
                                while (x.isEmpty()) c.awaitUninterruptibly();
                                x.add(2);
                            } finally {
                                l.unlock();
                            }
                        },
                        () -> {
                            l.lock();
                            try {
                                x.add(1);
                                c.signalAll();
                            } finally {
                                l.unlock();
                            }
                        });
                return x;
            }
            case "condTimed" -> {
                var l = new ReentrantLock();
                var c = l.newCondition();
                List<Integer> x = new ArrayList<>();
                both(
                        () -> {
                            l.lock();
                            try {
                                while (x.isEmpty()) c.await(1, TimeUnit.SECONDS);
                                x.add(2);
                            } catch (InterruptedException e) {
                            } finally {
                                l.unlock();
                            }
                        },
                        () -> {
                            l.lock();
                            try {
                                x.add(1);
                                c.signalAll();
                            } finally {
                                l.unlock();
                            }
                        });
                return x;
            }
            case "tryLock" -> {
                var l = new ReentrantLock();
                List<Integer> x = new ArrayList<>();
                Runnable r = () -> {
                    try {
                        while (!l.tryLock(10, TimeUnit.MILLISECONDS)) {}
                    } catch (InterruptedException e) {
                    }
                    x.add(1);
                    l.unlock();
                };
                both(r, r);
                return x.size();
            }
            case "tryLockSpin" -> {
                var l = new ReentrantLock();
                List<Integer> x = new ArrayList<>();
                Runnable r = () -> {
                    while (!l.tryLock()) Thread.onSpinWait();
                    x.add(1);
                    l.unlock();
                };
                both(r, r);
                return x.size();
            }
            case "tryLockSpinBare" -> {
                var l = new ReentrantLock();
                List<Integer> x = new ArrayList<>();
                Runnable r = () -> {
                    while (!l.tryLock()) {}
                    x.add(1);
                    l.unlock();
                };
                both(r, r);
                return x.size();
            }
            case "sem" -> {
                var l = new Semaphore(1, true);
                List<Integer> x = new ArrayList<>();
                Runnable r = () -> {
                    l.acquireUninterruptibly();
                    x.add(1);
                    l.release();
                };
                both(r, r, r);
                return x.size();
            }
            case "barrier" -> {
                var b = new CyclicBarrier(2);
                List<Integer> x = new Vector<>();
                Runnable r = () -> {
                    try {
                        x.add(1);
                        b.await();
                        x.size();
                        b.await();
                    } catch (Exception e) {
                        x.add(9);
                    }
                };
                both(r, r);
                return x;
            }
            case "barrierAction" -> {
                List<Integer> x = new ArrayList<>();
                int[] a = new int[2];
                var b = new CyclicBarrier(2, () -> x.add(a[0] + a[1]));
                both(
                        () -> {
                            a[0] = 1;
                            try {
                                b.await();
                            } catch (Exception e) {
                            }
                        },
                        () -> {
                            a[1] = 1;
                            try {
                                b.await(1, TimeUnit.DAYS);
                            } catch (Exception e) {
                            }
                        });
                return x;
            }
            case "phaser" -> {
                var p = new Phaser(2);
                AtomicInteger n = new AtomicInteger();
                Runnable r = () -> {
                    n.incrementAndGet();
                    p.arriveAndAwaitAdvance();
                    if (n.get() < 2) throw new IllegalStateException();
                    p.arriveAndDeregister();
                };
                both(r, r);
                return n;
            }
            case "exchanger" -> {
                var e = new Exchanger<List<Integer>>();
                Set<Object> s = ConcurrentHashMap.newKeySet();
                both(
                        () -> {
                            try {
                                s.add(e.exchange(new ArrayList<>(List.of(1))));
                            } catch (InterruptedException x) {
                            }
                        },
                        () -> {
                            try {
                                s.add(e.exchange(new ArrayList<>(List.of(2))));
                            } catch (InterruptedException x) {
                            }
                        });
                return s.size();
            }
            case "exchangerTimed" -> {
                var e = new Exchanger<List<Integer>>();
                Set<Object> s = ConcurrentHashMap.newKeySet();
                both(
                        () -> {
                            try {
                                s.add(e.exchange(new ArrayList<>(List.of(1)), 1, TimeUnit.DAYS));
                            } catch (Exception x) {
                            }
                        },
                        () -> {
                            try {
                                s.add(e.exchange(new ArrayList<>(List.of(2)), 1, TimeUnit.DAYS));
                            } catch (Exception x) {
                            }
                        });
                return s.size();
            }
            case "transfer" -> {
                var q = new LinkedTransferQueue<List<Integer>>();
                int[] n = {0};
                both(
                        () -> {
                            try {
                                q.transfer(new ArrayList<>(List.of(1)));
                            } catch (InterruptedException e) {
                            }
                        },
                        () -> {
                            try {
                                List<Integer> l = q.take();
                                l.add(2);
                                n[0] = l.size();
                            } catch (InterruptedException e) {
                            }
                        });
                return n[0];
            }
            case "delayQ" -> {
                class D implements Delayed {
                    final long at = System.nanoTime() + 5_000_000;

                    public long getDelay(TimeUnit u) {
                        return u.convert(at - System.nanoTime(), TimeUnit.NANOSECONDS);
                    }

                    public int compareTo(Delayed o) {
                        return Long.compare(at, ((D) o).at);
                    }
                }
                var q = new DelayQueue<D>();
                both(() -> q.add(new D()), () -> {
                    try {
                        q.take();
                    } catch (InterruptedException e) {
                    }
                });
                return q.size();
            }
            case "sched" -> {
                var x = Executors.newScheduledThreadPool(1);
                var n = new AtomicInteger();
                var l = new CountDownLatch(3);
                var f = x.scheduleAtFixedRate(
                        () -> {
                            n.incrementAndGet();
                            l.countDown();
                        },
                        1,
                        1,
                        TimeUnit.MILLISECONDS);
                l.await();
                f.cancel(false);
                x.shutdown();
                return x.awaitTermination(1, TimeUnit.DAYS) && n.get() >= 3;
            }
            case "schedDelay" -> {
                var x = Executors.newSingleThreadScheduledExecutor();
                List<Integer> n = new ArrayList<>();
                var l = new CountDownLatch(2);
                x.scheduleWithFixedDelay(
                        () -> {
                            n.add(1);
                            l.countDown();
                        },
                        0,
                        5,
                        TimeUnit.MILLISECONDS);
                l.await();
                x.shutdownNow();
                x.awaitTermination(1, TimeUnit.DAYS);
                return n.size() >= 2;
            }
            case "pool3" -> {
                var x = Executors.newFixedThreadPool(2);
                List<Future<Integer>> f = new ArrayList<>();
                for (int i = 0; i < 3; i++) {
                    int k = i;
                    f.add(x.submit(() -> k));
                }
                int s = 0;
                for (var g : f) s += g.get();
                x.shutdown();
                return s;
            }
            case "reject" -> {
                var x = new ThreadPoolExecutor(
                        1,
                        1,
                        0,
                        TimeUnit.SECONDS,
                        new ArrayBlockingQueue<>(1),
                        new ThreadPoolExecutor.CallerRunsPolicy());
                var n = new AtomicInteger();
                for (int i = 0; i < 4; i++) x.execute(n::incrementAndGet);
                x.shutdown();
                x.awaitTermination(1, TimeUnit.DAYS);
                return n;
            }
            case "poolTimeout" -> {
                var x = new ThreadPoolExecutor(0, 2, 1, TimeUnit.MILLISECONDS, new SynchronousQueue<>());
                int s = x.submit(() -> 1).get();
                Thread.sleep(5);
                s += x.submit(() -> 2).get();
                Thread.sleep(50);
                return s + " " + x.getPoolSize();
            }
            case "cancel" -> {
                var x = Executors.newCachedThreadPool();
                var f = x.submit(() -> {
                    Thread.sleep(1_000_000);
                    return 1;
                });
                f.cancel(true);
                x.shutdown();
                return x.awaitTermination(1, TimeUnit.HOURS) + " " + f.isCancelled();
            }
            case "cfAny" -> {
                var a = CompletableFuture.supplyAsync(() -> 1);
                var b = new CompletableFuture<Integer>();
                return CompletableFuture.anyOf(a, b).get();
            }
            case "cfTimeout" -> {
                try {
                    return new CompletableFuture<Integer>()
                            .orTimeout(5, TimeUnit.MILLISECONDS)
                            .get();
                } catch (ExecutionException e) {
                    return e.getCause().getClass().getSimpleName();
                }
            }
            case "cfExc" -> {
                return CompletableFuture.supplyAsync(() -> {
                            if (true) throw new IllegalStateException();
                            return 1;
                        })
                        .exceptionally(e -> 5)
                        .thenCompose(v -> CompletableFuture.supplyAsync(() -> v + 1))
                        .get();
            }
            case "cfList" -> {
                List<Integer> l = new ArrayList<>();
                CompletableFuture<Void> c = CompletableFuture.completedFuture(null);
                for (int i = 0; i < 3; i++) {
                    int k = i;
                    c = c.thenRunAsync(() -> l.add(k));
                }
                c.join();
                return l;
            }
            case "cfCombine" -> {
                var a = CompletableFuture.supplyAsync(() -> new ArrayList<>(List.of(1)));
                var b = CompletableFuture.supplyAsync(() -> new ArrayList<>(List.of(2)));
                return a.thenCombine(b, (x, y) -> {
                            x.addAll(y);
                            return x;
                        })
                        .get();
            }
            case "virtualMany" -> {
                var n = new AtomicInteger();
                try (var x = Executors.newVirtualThreadPerTaskExecutor()) {
                    for (int i = 0; i < 4; i++) x.submit(n::incrementAndGet);
                }
                return n;
            }
            case "virtualLock" -> {
                var l = new ReentrantLock();
                List<Integer> n = new ArrayList<>();
                try (var x = Executors.newVirtualThreadPerTaskExecutor()) {
                    for (int i = 0; i < 2; i++)
                        x.submit(() -> {
                            l.lock();
                            try {
                                n.add(1);
                            } finally {
                                l.unlock();
                            }
                        });
                }
                return n.size();
            }
            case "virtualSync" -> {
                List<Integer> n = new ArrayList<>();
                try (var x = Executors.newVirtualThreadPerTaskExecutor()) {
                    for (int i = 0; i < 3; i++)
                        x.submit(() -> {
                            synchronized (n) {
                                n.add(1);
                            }
                        });
                }
                return n.size();
            }
            case "publisher" -> {
                List<Integer> got = new ArrayList<>();
                CompletableFuture<Void> d;
                try (var p = new SubmissionPublisher<Integer>()) {
                    d = p.consume(got::add);
                    p.submit(1);
                    p.submit(2);
                }
                d.get();
                return got;
            }
            case "cslm" -> {
                var m = new ConcurrentSkipListMap<Integer, Integer>();
                both(
                        () -> {
                            m.put(1, 1);
                            m.remove(2);
                        },
                        () -> {
                            m.put(2, 2);
                            m.merge(1, 1, Integer::sum);
                        });
                return m.containsKey(1);
            }
            case "chmCompute" -> {
                var m = new ConcurrentHashMap<String, Integer>();
                Runnable r = () -> m.compute("a", (k, v) -> v == null ? 1 : v + 1);
                both(r, r, () -> m.merge("a", 1, Integer::sum));
                return m;
            }
            case "chmResize" -> {
                var m = new ConcurrentHashMap<Integer, Integer>(2);
                both(
                        () -> {
                            for (int i = 0; i < 9; i++) m.put(i, i);
                        },
                        () -> {
                            for (int i = 9; i < 18; i++) m.put(i, i);
                        });
                return m.size();
            }
            case "chmList" -> {
                var m = new ConcurrentHashMap<String, List<Integer>>();
                Runnable r = () -> m.compute("a", (k, v) -> {
                    if (v == null) v = new ArrayList<>();
                    v.add(1);
                    return v;
                });
                both(r, r);
                return m.get("a").size();
            }
            case "chmReduce" -> {
                var m = new ConcurrentHashMap<Integer, Integer>();
                for (int i = 0; i < 5; i++) m.put(i, i);
                return m.reduceValues(1, Integer::sum) + " " + m.search(1, (k, v) -> v == 3 ? k : null);
            }
            case "collectPar" -> {
                return IntStream.range(0, 6)
                        .boxed()
                        .parallel()
                        .collect(Collectors.groupingByConcurrent(i -> i % 2, Collectors.summingInt(i -> i)));
            }
            case "collectPar2" -> {
                return IntStream.range(0, 6)
                        .boxed()
                        .parallel()
                        .collect(Collectors.groupingBy(i -> i % 2, TreeMap::new, Collectors.toList()));
            }
            case "sortPar" -> {
                return Stream.of(3, 1, 2, 5, 4)
                        .parallel()
                        .sorted()
                        .map(i -> i * 2)
                        .toList();
            }
            case "waitNotify" -> {
                Object m = new Object();
                boolean[] r = {false};
                List<Integer> l = new ArrayList<>();
                both(
                        () -> {
                            synchronized (m) {
                                while (!r[0])
                                    try {
                                        m.wait();
                                    } catch (InterruptedException e) {
                                    }
                                l.add(2);
                            }
                        },
                        () -> {
                            l.add(1);
                            synchronized (m) {
                                r[0] = true;
                                m.notify();
                            }
                        });
                return l;
            }
            case "waitTimed" -> {
                Object m = new Object();
                boolean[] r = {false};
                List<Integer> l = new ArrayList<>();
                both(
                        () -> {
                            synchronized (m) {
                                while (!r[0])
                                    try {
                                        m.wait(10);
                                    } catch (InterruptedException e) {
                                    }
                                l.add(2);
                            }
                        },
                        () -> {
                            l.add(1);
                            synchronized (m) {
                                r[0] = true;
                                m.notify();
                            }
                        });
                return l;
            }
            case "park" -> {
                var done = new AtomicBoolean();
                List<Integer> l = new ArrayList<>();
                Thread t = new Thread(() -> {
                    while (!done.get()) LockSupport.park();
                    l.add(2);
                });
                t.start();
                l.add(1);
                done.set(true);
                LockSupport.unpark(t);
                t.join();
                return l;
            }
            case "spinVol" -> {
                var f = new AtomicBoolean();
                List<Integer> l = new ArrayList<>();
                both(
                        () -> {
                            while (!f.get()) {}
                            l.add(2);
                        },
                        () -> {
                            l.add(1);
                            f.set(true);
                        });
                return l;
            }
            case "spinCas" -> {
                var f = new AtomicBoolean();
                List<Integer> l = new ArrayList<>();
                Runnable r = () -> {
                    while (!f.compareAndSet(false, true)) {}
                    l.add(1);
                    f.set(false);
                };
                both(r, r);
                return l.size();
            }
            case "ticket" -> {
                var next = new AtomicInteger();
                var now = new AtomicInteger();
                List<Integer> l = new ArrayList<>();
                Runnable r = () -> {
                    int me = next.getAndIncrement();
                    while (now.get() != me) {}
                    l.add(me);
                    now.incrementAndGet();
                };
                both(r, r, r);
                return l;
            }
            case "backoff" -> {
                var f = new AtomicBoolean();
                List<Integer> l = new ArrayList<>();
                Runnable r = () -> {
                    int d = 1;
                    while (!f.compareAndSet(false, true)) {
                        for (int i = 0; i < d; i++) Thread.onSpinWait();
                        d = Math.min(64, d * 2);
                    }
                    l.add(1);
                    f.set(false);
                };
                both(r, r);
                return l.size();
            }
            case "countingSpin" -> {
                var f = new AtomicBoolean();
                List<Integer> l = new ArrayList<>();
                both(
                        () -> {
                            int n = 0;
                            while (!f.get()) {
                                if (++n > 100) {
                                    Thread.yield();
                                    n = 0;
                                }
                            }
                            l.add(2);
                        },
                        () -> {
                            l.add(1);
                            f.set(true);
                        });
                return l;
            }
            case "pollLoop" -> {
                var q = new ConcurrentLinkedQueue<Integer>();
                int[] s = {0};
                both(
                        () -> {
                            int n = 0;
                            while (n < 2) {
                                Integer v = q.poll();
                                if (v != null) {
                                    s[0] += v;
                                    n++;
                                }
                            }
                        },
                        () -> {
                            q.add(1);
                            q.add(2);
                        });
                return s[0];
            }
            case "treiber" -> {
                record N(int v, Object next) {}
                var h = new AtomicReference<N>();
                Runnable r = () -> {
                    N o;
                    do {
                        o = h.get();
                    } while (!h.compareAndSet(o, new N(1, o)));
                };
                both(r, r);
                int n = 0;
                for (N x = h.get(); x != null; x = (N) x.next()) n++;
                return n;
            }
            case "adder" -> {
                var a = new LongAdder();
                both(a::increment, a::increment, a::increment);
                return a;
            }
            case "accum" -> {
                var a = new LongAccumulator(Long::max, 0);
                both(() -> a.accumulate(3), () -> a.accumulate(5));
                return a;
            }
            case "logger" -> {
                var l = java.util.logging.Logger.getLogger("x");
                l.setUseParentHandlers(false);
                both(() -> l.info("a"), () -> l.info("b"));
                return "ok";
            }
            case "format" -> {
                Set<String> s = ConcurrentHashMap.newKeySet();
                both(() -> s.add(String.format("%05d %s", 3, "x")), () -> s.add(String.format("%,d", 12345)));
                return new TreeSet<>(s);
            }
            case "random" -> {
                int[] a = new int[2];
                both(() -> a[0] = ThreadLocalRandom.current().nextInt(5), () -> a[1] = new Random().nextInt(5));
                return a[0] < 5 && a[1] < 5;
            }
            case "uuid" -> {
                Set<Object> s = ConcurrentHashMap.newKeySet();
                both(() -> s.add(UUID.randomUUID()), () -> s.add(UUID.randomUUID()));
                return s.size();
            }
            case "threadLocal" -> {
                var t = ThreadLocal.withInitial(() -> new ArrayList<Integer>());
                Set<Integer> s = ConcurrentHashMap.newKeySet();
                both(
                        () -> {
                            t.get().add(1);
                            s.add(t.get().size());
                        },
                        () -> {
                            t.get().add(1);
                            s.add(t.get().size());
                        });
                return s;
            }
            case "cow" -> {
                var l = new CopyOnWriteArrayList<Integer>();
                both(
                        () -> {
                            l.add(1);
                            l.addIfAbsent(2);
                        },
                        () -> {
                            l.addIfAbsent(2);
                            for (int i : l) l.remove((Integer) 7);
                        });
                return new TreeSet<>(l) + " " + l.size();
            }
            case "deque" -> {
                var q = new LinkedBlockingDeque<Integer>(1);
                int[] s = {0};
                both(
                        () -> {
                            try {
                                q.putFirst(1);
                                q.putLast(2);
                            } catch (InterruptedException e) {
                            }
                        },
                        () -> {
                            try {
                                s[0] = q.takeLast() + q.takeFirst();
                            } catch (InterruptedException e) {
                            }
                        });
                return s[0];
            }
            case "syncList" -> {
                var l = Collections.synchronizedList(new ArrayList<Integer>());
                both(() -> l.add(1), () -> {
                    l.add(2);
                    synchronized (l) {
                        for (int i : l) {}
                    }
                });
                return l.size();
            }
            case "timerTwo" -> {
                Timer t = new Timer(true);
                var l = new CountDownLatch(2);
                List<Integer> x = new ArrayList<>();
                t.schedule(
                        new TimerTask() {
                            public void run() {
                                x.add(1);
                                l.countDown();
                            }
                        },
                        5);
                t.schedule(
                        new TimerTask() {
                            public void run() {
                                x.add(2);
                                l.countDown();
                            }
                        },
                        10);
                l.await();
                return x;
            }
            case "interruptSleep" -> {
                boolean[] b = {false};
                Thread t = new Thread(() -> {
                    try {
                        Thread.sleep(1_000_000);
                    } catch (InterruptedException e) {
                        b[0] = true;
                    }
                });
                t.start();
                t.interrupt();
                t.join();
                return b[0];
            }
            case "daemonQ" -> {
                var q = new LinkedBlockingQueue<Runnable>();
                Thread t = new Thread(() -> {
                    try {
                        while (true) q.take().run();
                    } catch (InterruptedException e) {
                    }
                });
                t.setDaemon(true);
                t.start();
                var f = new FutureTask<>(() -> 7);
                q.add(f);
                return f.get();
            }
            case "lazyHolder" -> {
                Set<Object> s = ConcurrentHashMap.newKeySet();
                both(() -> s.add(Holder.X), () -> s.add(Holder.X));
                return s.size();
            }
            case "dcl" -> {
                Set<Object> s = ConcurrentHashMap.newKeySet();
                Lazily d = new Lazily();
                both(() -> s.add(d.get()), () -> s.add(d.get()));
                return s.size();
            }
            default -> throw new IllegalArgumentException(name);
        }
    }
}
