package examples.threads;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.*;

/**
 * Rules of threads, locks, pools and futures that have one answer whatever the order of steps: the JVM's, which
 * {@code ThreadRulesTest} asks for. Nothing here prints a thread's id, and waits are for a state, not for a time.
 */
public class ThreadRules {
    interface B {
        Object run() throws Throwable;
    }

    static String t(B b) {
        try {
            return String.valueOf(b.run());
        } catch (Throwable e) {
            return e.getClass().getSimpleName() + ":" + e.getMessage();
        }
    }

    static Thread go(Runnable r) {
        Thread x = new Thread(r);
        x.start();
        return x;
    }

    static void end(Thread x) {
        try {
            x.join();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    public static String states() {
        Thread x = new Thread(() -> {});
        var a = x.getState();
        boolean al = x.isAlive();
        x.start();
        end(x);
        return a + " " + al + " " + x.getState() + " " + x.isAlive() + " "
                + t(() -> {
                    x.start();
                    return 1;
                });
    }

    public static String waitingState() throws Exception {
        Object l = new Object();
        Thread x = go(() -> {
            synchronized (l) {
                try {
                    l.wait();
                } catch (InterruptedException e) {
                }
            }
        });
        while (x.getState() != Thread.State.WAITING) Thread.sleep(1);
        var s = x.getState();
        x.interrupt();
        end(x);
        return s + " " + x.getState();
    }

    public static String timedStates() throws Exception {
        Thread x = go(() -> {
            try {
                Thread.sleep(100000);
            } catch (InterruptedException e) {
            }
        });
        while (x.getState() == Thread.State.RUNNABLE) Thread.sleep(1);
        var s = x.getState();
        x.interrupt();
        end(x);
        return "" + s;
    }

    public static String blockedState() throws Exception {
        Object l = new Object();
        Thread x;
        Thread.State s;
        synchronized (l) {
            x = go(() -> {
                synchronized (l) {
                }
            });
            while (x.getState() == Thread.State.RUNNABLE) Thread.sleep(1);
            s = x.getState();
        }
        end(x);
        return "" + s;
    }

    public static String parkStates() throws Exception {
        Thread x = go(() -> LockSupport.park("b"));
        while (x.getState() == Thread.State.RUNNABLE) Thread.sleep(1);
        String s = x.getState() + " " + LockSupport.getBlocker(x);
        LockSupport.unpark(x);
        end(x);
        return s + " " + LockSupport.getBlocker(x);
    }

    public static String interruptSelf() {
        Thread.currentThread().interrupt();
        String a = "" + Thread.currentThread().isInterrupted() + Thread.interrupted() + Thread.interrupted();
        Thread.currentThread().interrupt();
        String b = t(() -> {
            Thread.sleep(1);
            return "slept";
        });
        return a + b + Thread.currentThread().isInterrupted();
    }

    public static String interruptedWait() {
        Object l = new Object();
        Thread.currentThread().interrupt();
        return t(() -> {
                    synchronized (l) {
                        l.wait(1);
                    }
                    return 1;
                })
                + Thread.interrupted();
    }

    public static String interruptedJoin() {
        Thread.currentThread().interrupt();
        Thread x = new Thread(() -> {});
        String a = t(() -> {
            x.join();
            return "joined unstarted";
        });
        Thread.interrupted();
        return a;
    }

    public static String interruptedJoinEnded() {
        Thread x = go(() -> {});
        end(x);
        Thread.currentThread().interrupt();
        String a = t(() -> {
            x.join();
            return "joined";
        });
        return a + Thread.interrupted();
    }

    public static String interruptedJoinTimed() {
        Thread x = go(() -> {});
        end(x);
        Thread.currentThread().interrupt();
        String a = t(() -> {
            x.join(5);
            return "joined";
        });
        boolean i = Thread.interrupted();
        Thread.currentThread().interrupt();
        return a + i + t(() -> x.join(Duration.ofMillis(5))) + Thread.interrupted();
    }

    public static String joinDuration() {
        Thread u = new Thread(() -> {});
        String a = t(() -> u.join(Duration.ofMillis(1)));
        Thread x = go(() -> {});
        end(x);
        return a + " " + t(() -> x.join(Duration.ZERO)) + t(() -> x.join(Duration.ofMillis(-5)));
    }

    public static String badArguments() {
        Object l = new Object();
        return t(() -> {
                    Thread.sleep(-1);
                    return 1;
                })
                + "|"
                + t(() -> {
                    Thread.sleep(1, 1000000);
                    return 1;
                })
                + "|"
                + t(() -> {
                    synchronized (l) {
                        l.wait(-1);
                    }
                    return 1;
                })
                + "|"
                + t(() -> {
                    synchronized (l) {
                        l.wait(1, -1);
                    }
                    return 1;
                })
                + "|"
                + t(() -> {
                    new Thread(() -> {}).join(-1);
                    return 1;
                })
                + "|"
                + t(() -> {
                    new Thread(() -> {}).join(1, 1000000);
                    return 1;
                });
    }

    public static String notOwner() {
        Object l = new Object();
        return t(() -> {
                    l.wait();
                    return 1;
                })
                + "|"
                + t(() -> {
                    l.notify();
                    return 1;
                })
                + "|"
                + t(() -> {
                    l.notifyAll();
                    return 1;
                })
                + "|"
                + t(() -> {
                    l.wait(-1);
                    return 1;
                })
                + "|" + Thread.holdsLock(l) + t(() -> Thread.holdsLock(null));
    }

    public static String daemonRules() {
        Thread x = new Thread(() -> {});
        x.setDaemon(true);
        boolean a = x.isDaemon();
        x.start();
        end(x);
        return a
                + t(() -> {
                    x.setDaemon(false);
                    return x.isDaemon();
                });
    }

    public static String priorities() {
        Thread x = new Thread(() -> {});
        return x.getPriority()
                + t(() -> {
                    x.setPriority(0);
                    return 1;
                })
                + t(() -> {
                    x.setPriority(11);
                    return 1;
                })
                + t(() -> {
                    x.setPriority(3);
                    return x.getPriority();
                });
    }

    public static String names() {
        Thread x = new Thread(() -> {}, "n");
        return x.getName()
                + t(() -> {
                    x.setName(null);
                    return 1;
                })
                + t(() -> new Thread((String) null))
                + t(() -> {
                    Thread y = Thread.ofPlatform().name("w", 3).unstarted(() -> {});
                    return y.getName();
                });
    }

    public static String builders() {
        var b = Thread.ofPlatform().name("w-", 0).daemon().priority(4);
        Thread x = b.unstarted(() -> {}), y = b.unstarted(() -> {});
        return x.getName() + " " + y.getName() + " " + y.getPriority() + x.isDaemon() + y.isDaemon()
                + t(() -> Thread.ofPlatform().name("q", -1))
                + t(() -> Thread.ofVirtual().unstarted(null));
    }

    public static String virtual() {
        Thread x = Thread.ofVirtual().name("v").unstarted(() -> {});
        return x.isVirtual() + " " + x.isDaemon() + x.getPriority()
                + x.getThreadGroup().getName()
                + t(() -> {
                    x.setDaemon(false);
                    return 1;
                })
                + t(() -> {
                    x.setPriority(1);
                    return x.getPriority();
                })
                + x.getState();
    }

    public static String uncaught() {
        StringBuffer sb = new StringBuffer();
        Thread x = new Thread(
                () -> {
                    throw new IllegalStateException("x");
                },
                "u");
        x.setUncaughtExceptionHandler(
                (h, e) -> sb.append(h.getName()).append(e.getMessage()).append(h.getState()));
        x.start();
        end(x);
        return sb + " " + x.getUncaughtExceptionHandler();
    }

    public static String inheritable() {
        InheritableThreadLocal<String> l = new InheritableThreadLocal<>() {
            protected String childValue(String p) {
                return p + "c";
            }
        };
        l.set("a");
        String[] r = new String[2];
        Thread x = new Thread(() -> r[0] = l.get());
        l.set("b");
        x.start();
        end(x);
        Thread y = Thread.ofPlatform().inheritInheritableThreadLocals(false).start(() -> r[1] = l.get());
        end(y);
        return r[0] + r[1];
    }

    public static String lockMisuse() {
        ReentrantLock l = new ReentrantLock();
        Condition c = l.newCondition();
        return t(() -> {
                    l.unlock();
                    return 1;
                })
                + "|"
                + t(() -> {
                    c.signal();
                    return 1;
                })
                + "|"
                + t(() -> {
                    c.await(1, TimeUnit.MILLISECONDS);
                    return 1;
                })
                + "|" + l.isLocked() + l.isHeldByCurrentThread() + l.getHoldCount();
    }

    public static String lockStrings() {
        ReentrantLock l = new ReentrantLock(true);
        l.lock();
        l.lock();
        String s = l.toString().replaceAll("@[0-9a-f]+", "@");
        l.unlock();
        return s + l.isFair() + l.getHoldCount() + l.toString().replaceAll("@[0-9a-f]+", "@");
    }

    public static String condAwaitInterrupted() {
        ReentrantLock l = new ReentrantLock();
        Condition c = l.newCondition();
        Thread.currentThread().interrupt();
        l.lock();
        String a = t(() -> {
            c.await();
            return 1;
        });
        String b = "" + l.isHeldByCurrentThread() + Thread.interrupted();
        return a
                + b
                + t(() -> c.awaitNanos(0) <= 0)
                + t(() -> c.awaitNanos(-7) <= 0)
                + t(() -> c.await(-1, TimeUnit.SECONDS))
                + t(() -> c.awaitUntil(new Date(0)));
    }

    public static String rwLock() {
        ReentrantReadWriteLock l = new ReentrantReadWriteLock();
        l.readLock().lock();
        boolean up = l.writeLock().tryLock();
        l.readLock().unlock();
        l.writeLock().lock();
        l.readLock().lock();
        l.writeLock().unlock();
        return up + " " + l.getReadLockCount() + l.getReadHoldCount() + l.isWriteLocked()
                + t(() -> {
                    l.writeLock().unlock();
                    return 1;
                })
                + t(() -> l.readLock().newCondition()) + l.toString().replaceAll("@[0-9a-f]+", "@");
    }

    public static String stamped() {
        StampedLock l = new StampedLock();
        long o = l.tryOptimisticRead();
        long w = l.writeLock();
        boolean v = l.validate(o);
        long r = l.tryConvertToReadLock(w);
        long w2 = l.tryConvertToWriteLock(r);
        l.unlockWrite(w2);
        return o + " " + w + " " + v + " " + r + " " + w2
                + t(() -> {
                    l.unlock(w);
                    return 1;
                })
                + l.toString().replaceAll("@[0-9a-f]+", "@");
    }

    public static String latchBarrier() {
        CountDownLatch c = new CountDownLatch(1);
        return t(() -> c.await(0, TimeUnit.SECONDS))
                + t(() -> new CountDownLatch(-1))
                + t(() -> new CyclicBarrier(0))
                + t(() -> {
                    CyclicBarrier b = new CyclicBarrier(2);
                    try {
                        b.await(1, TimeUnit.MILLISECONDS);
                    } catch (TimeoutException e) {
                        return "timeout" + b.isBroken() + b.getNumberWaiting() + t(() -> b.await());
                    }
                    return 1;
                })
                + t(() -> {
                    CyclicBarrier b = new CyclicBarrier(1, () -> {
                        throw new RuntimeException("act");
                    });
                    return t(() -> b.await()) + b.isBroken();
                });
    }

    public static String semaphore() {
        Semaphore s = new Semaphore(1);
        s.release(2);
        return s.availablePermits()
                + t(() -> s.tryAcquire(4))
                + s.drainPermits()
                + t(() -> {
                    s.release(-1);
                    return 1;
                })
                + t(() -> s.tryAcquire(1, 1, TimeUnit.MILLISECONDS))
                + s.toString().replaceAll("@[0-9a-f]+", "@");
    }

    public static String phaser() {
        Phaser p = new Phaser(1);
        int a = p.arrive();
        int b = p.arriveAndDeregister();
        return a + " " + b + p.isTerminated() + p.register() + p.awaitAdvance(0) + t(() -> p.arrive());
    }

    public static String exchangerTimeout() {
        return t(() -> new Exchanger<String>().exchange("a", 1, TimeUnit.MILLISECONDS));
    }

    public static String futures() {
        var f = new CompletableFuture<Integer>();
        String a = t(() -> f.get(1, TimeUnit.MILLISECONDS));
        f.completeExceptionally(new IllegalStateException("i"));
        return a
                + t(() -> f.get())
                + t(() -> f.join())
                + t(() -> f.getNow(3))
                + f.isCompletedExceptionally()
                + f.state()
                + t(() -> f.resultNow())
                + t(() -> f.exceptionNow())
                + t(() -> {
                    var g = new CompletableFuture<Integer>();
                    g.cancel(true);
                    return t(() -> g.get()) + g.state() + g.isCancelled();
                });
    }

    public static String pool() throws Exception {
        ExecutorService p = Executors.newFixedThreadPool(1);
        var f = p.submit(() -> {
            throw new java.io.IOException("io");
        });
        String a = t(() -> f.get());
        var started = new CountDownLatch(1); // Not getActiveCount(): the worker can still be counted for f, g not begun.
        var g = p.submit(() -> {
            started.countDown();
            Thread.sleep(100000);
            return 1;
        });
        var q = p.submit(() -> 2);
        started.await();
        List<Runnable> left = p.shutdownNow();
        boolean end = p.awaitTermination(1, TimeUnit.SECONDS);
        return a
                + left.size()
                + end
                + t(() -> g.get())
                + q.isDone()
                + t(() -> p.submit(() -> 1)).startsWith("RejectedExecution")
                + p.isTerminated();
    }

    public static String poolClose() throws Exception {
        var n = new AtomicInteger();
        try (var p = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 3; i++) p.submit(n::incrementAndGet);
        }
        return "" + n;
    }

    public static String scheduled() throws Exception {
        var p = Executors.newScheduledThreadPool(1);
        StringBuffer sb = new StringBuffer();
        var a = p.schedule(
                () -> {
                    sb.append("b");
                },
                30,
                TimeUnit.MILLISECONDS);
        p.schedule(
                () -> {
                    sb.append("a");
                },
                1,
                TimeUnit.MILLISECONDS);
        a.get();
        p.shutdown();
        return sb + "" + p.awaitTermination(1, TimeUnit.SECONDS);
    }

    public static String fixedRateThrows() throws Exception {
        var p = Executors.newScheduledThreadPool(1);
        var n = new AtomicInteger();
        var f = p.scheduleAtFixedRate(
                () -> {
                    if (n.incrementAndGet() == 3) throw new RuntimeException("3");
                },
                0,
                1,
                TimeUnit.MILLISECONDS);
        String a = t(() -> f.get());
        p.shutdown();
        return a + n;
    }

    public static String timer() throws Exception {
        Timer x = new Timer("tm", true);
        var l = new CountDownLatch(2);
        x.schedule(
                new TimerTask() {
                    public void run() {
                        l.countDown();
                    }
                },
                1,
                1);
        l.await();
        x.cancel();
        return t(() -> {
                    x.schedule(
                            new TimerTask() {
                                public void run() {}
                            },
                            1);
                    return 1;
                })
                + x.purge();
    }

    public static String forkJoin() throws Exception {
        var p = new ForkJoinPool(2);
        var f = p.submit(() -> {
            throw new IllegalStateException("fj");
        });
        String a = t(() -> f.get());
        String b = t(() -> f.join());
        p.shutdown();
        return a + "|" + b + p.awaitTermination(1, TimeUnit.SECONDS) + f.isCompletedAbnormally();
    }

    public static String interruptParked() throws Exception {
        boolean[] r = new boolean[2];
        Thread x = go(() -> {
            LockSupport.park();
            r[0] = Thread.currentThread().isInterrupted();
            LockSupport.park();
            r[1] = true;
        });
        x.interrupt();
        end(x);
        return r[0] + " " + r[1] + x.isInterrupted();
    }

    public static String interruptUnstarted() {
        boolean[] r = new boolean[1];
        Thread x = new Thread(() -> r[0] = Thread.currentThread().isInterrupted());
        x.interrupt();
        boolean b = x.isInterrupted();
        x.start();
        end(x);
        return b + " " + r[0] + x.isInterrupted();
    }

    public static String condOrder() throws Exception {
        ReentrantLock l = new ReentrantLock();
        Condition c = l.newCondition();
        StringBuffer sb = new StringBuffer();
        List<Thread> ts = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            int n = i;
            ts.add(go(() -> {
                l.lock();
                try {
                    c.awaitUninterruptibly();
                    sb.append(n);
                } finally {
                    l.unlock();
                }
            }));
            while (true) {
                l.lock();
                int q = l.getWaitQueueLength(c);
                l.unlock();
                if (q == i + 1) break;
                Thread.sleep(1);
            }
        }
        for (int i = 0; i < 3; i++) {
            l.lock();
            c.signal();
            l.unlock();
            int n = i;
            while (sb.length() < n + 1) Thread.sleep(1);
        }
        for (Thread x : ts) end(x);
        return "" + sb;
    }

    public static String fairQueue() throws Exception {
        ReentrantLock l = new ReentrantLock(true);
        StringBuffer sb = new StringBuffer();
        List<Thread> ts = new ArrayList<>();
        l.lock();
        for (int i = 0; i < 3; i++) {
            int n = i;
            ts.add(go(() -> {
                l.lock();
                sb.append(n);
                l.unlock();
            }));
            while (l.getQueueLength() < i + 1) Thread.sleep(1);
        }
        l.unlock();
        for (Thread x : ts) end(x);
        return "" + sb;
    }

    public static String nestedMonitorWait() throws Exception {
        Object l = new Object();
        boolean[] go = {false};
        Thread x;
        synchronized (l) {
            synchronized (l) {
                x = go(() -> {
                    synchronized (l) {
                        go[0] = true;
                        l.notify();
                    }
                });
                while (!go[0]) l.wait();
            }
        }
        end(x);
        return "" + go[0] + Thread.holdsLock(l);
    }

    public static String threadLocalWithInitial() {
        ThreadLocal<Integer> l = ThreadLocal.withInitial(() -> 4);
        int a = l.get();
        l.set(5);
        l.remove();
        return a + "" + l.get();
    }

    public static String sleepZero() throws Exception {
        Thread.sleep(0);
        Thread.sleep(0, 0);
        Thread.sleep(Duration.ofMillis(-1));
        Thread.yield();
        Thread.onSpinWait();
        return "ok";
    }

    public static String currentName() throws Exception {
        String[] r = new String[1];
        Thread x = new Thread(() -> r[0] = Thread.currentThread().getName(), "abc");
        x.start();
        end(x);
        return r[0] + (Thread.currentThread().getThreadGroup() != null);
    }
}
