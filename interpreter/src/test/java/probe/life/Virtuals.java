package probe.life;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/** Virtual threads: what java.lang.Thread's javadoc says is theirs, one line for each thing, and two programs with a race. */
public class Virtuals {
    private interface Cell {
        Object run() throws Throwable;
    }

    private static int n;
    private static final StringBuffer out = new StringBuffer();

    private static void line(String name, Cell cell) {
        Object said;
        try {
            said = cell.run();
        } catch (Throwable e) {
            said = e;
        }
        out.append(name).append(" -> ").append(said).append('\n');
    }

    private static int deeper(int i) {
        return deeper(i + 1) + 1;
    }

    public static Object all() {
        line("states", () -> {
            Object l = new Object();
            Thread t;
            synchronized (l) {
                t = Thread.ofVirtual().unstarted(() -> {
                    synchronized (l) { }
                });
                String s = "" + t.getState();
                t.start();
                while (t.getState() == Thread.State.RUNNABLE) Thread.sleep(1);
                out.append(s + t.getState() + " ");
            }
            t.join();
            return "";
        });
        line("sleeping", () -> {
            Thread t = Thread.startVirtualThread(() -> {
                try {
                    Thread.sleep(100000);
                } catch (InterruptedException e) { }
            });
            while (t.getState() != Thread.State.TIMED_WAITING) Thread.sleep(1);
            t.interrupt();
            t.join();
            return t.isInterrupted();
        });
        line("start again", () -> {
            Thread t = Thread.startVirtualThread(() -> { });
            t.join();
            try {
                t.start();
            } catch (IllegalThreadStateException e) {
                return "refused";
            }
            return "started";
        });
        line("run", () -> {
            boolean[] ran = new boolean[1];
            Thread t = Thread.ofVirtual().unstarted(() -> ran[0] = true);
            t.run();
            return ran[0];
        });
        line("stop", () -> {
            Thread.ofVirtual().unstarted(() -> { }).stop();
            return "stopped";
        });
        line("the others", () -> {
            int before = Thread.activeCount();
            CountDownLatch in = new CountDownLatch(1), end = new CountDownLatch(1);
            Thread t = Thread.startVirtualThread(() -> {
                in.countDown();
                try {
                    end.await();
                } catch (InterruptedException e) { }
            });
            in.await();
            String s = Thread.getAllStackTraces().containsKey(t) + " " + (Thread.activeCount() - before) + " " + ManagementFactory.getThreadMXBean().getThreadInfo(t.threadId());
            end.countDown();
            t.join();
            return s;
        });
        line("too deep", () -> {
            String[] s = new String[1];
            Thread.startVirtualThread(() -> {
                try {
                    deeper(0);
                } catch (StackOverflowError e) {
                    s[0] = "too deep";
                }
            }).join();
            return s[0];
        });
        line("without what is inherited", () -> {
            InheritableThreadLocal<String> in = new InheritableThreadLocal<>();
            in.set("mine");
            String[] s = new String[1];
            Thread.ofVirtual().inheritInheritableThreadLocals(false).start(() -> s[0] = in.get()).join();
            return s[0];
        });
        line("a virtual thread's own", () -> {
            boolean[] s = new boolean[2];
            Thread.startVirtualThread(() -> {
                Thread t = new Thread(() -> { });
                s[0] = t.isVirtual();
                s[1] = t.isDaemon();
            }).join();
            return s[0] + " " + s[1];
        });
        line("the default handler", () -> {
            String[] s = new String[1];
            Thread.setDefaultUncaughtExceptionHandler((t, e) -> s[0] = t.getName() + e);
            Thread.ofVirtual().name("n").start(() -> {
                throw new IllegalStateException("no");
            }).join();
            Thread.setDefaultUncaughtExceptionHandler(null);
            return s[0];
        });
        line("futures", () -> {
            try (var e = Executors.newVirtualThreadPerTaskExecutor()) {
                return CompletableFuture.supplyAsync(() -> 4, e).thenApplyAsync(x -> x + 1, e).get();
            }
        });
        line("shutdownNow", () -> {
            var e = Executors.newVirtualThreadPerTaskExecutor();
            CountDownLatch in = new CountDownLatch(1);
            var f = e.submit(() -> {
                in.countDown();
                Thread.sleep(1000000);
                return 1;
            });
            in.await();
            int left = e.shutdownNow().size();
            try {
                f.get();
            } catch (ExecutionException x) {
                return left + " " + x.getCause() + " " + e.awaitTermination(9, TimeUnit.SECONDS);
            }
            return "ended";
        });
        line("submit after the end", () -> {
            var e = Executors.newVirtualThreadPerTaskExecutor();
            e.close();
            return e.submit(() -> 1);
        });
        line("a pool of them", () -> {
            try (var e = Executors.newFixedThreadPool(2, Thread.ofVirtual().name("p", 0).factory())) {
                var all = new ArrayList<Callable<Integer>>();
                for (int i = 0; i < 6; i++) {
                    int k = i;
                    all.add(() -> k * k);
                }
                int sum = 0;
                for (var f : e.invokeAll(all)) sum += f.get();
                return sum;
            }
        });
        line("semaphore", () -> {
            Semaphore s = new Semaphore(2);
            AtomicInteger in = new AtomicInteger(), most = new AtomicInteger();
            try (var e = Executors.newVirtualThreadPerTaskExecutor()) {
                for (int i = 0; i < 6; i++) e.submit(() -> {
                    s.acquire();
                    most.accumulateAndGet(in.incrementAndGet(), Math::max);
                    Thread.sleep(5);
                    in.decrementAndGet();
                    s.release();
                    return 0;
                });
            }
            return most.get() <= 2;
        });
        line("random", () -> {
            boolean[] s = new boolean[1];
            Thread.startVirtualThread(() -> s[0] = ThreadLocalRandom.current().nextInt(5) < 5).join();
            return s[0];
        });
        line("start", () -> {
            Thread t = Thread.ofVirtual().name("v").start(() -> n++);
            t.join();
            return t.isVirtual() + " " + t.getName() + " " + t.isDaemon() + " " + t.getState() + " " + t.isAlive() + " " + t.getPriority() + " " + t.getThreadGroup() + " " + n + " " + t.toString().replaceAll("#[0-9]+", "#n").replaceAll("ForkJoinPool.*", "");
        });
        line("current", () -> {
            String[] s = new String[1];
            Thread t = Thread.startVirtualThread(() -> {
                Thread c = Thread.currentThread();
                s[0] = c.isVirtual() + " " + c.getState() + " " + c.getName() + "." + c.getThreadGroup().getName() + " " + c.isInterrupted() + " " + c.getStackTrace().length;
            });
            t.join();
            return s[0];
        });
        line("setDaemon", () -> {
            Thread t = Thread.ofVirtual().unstarted(() -> { });
            t.setDaemon(true);
            t.setPriority(3);
            try {
                t.setDaemon(false);
            } catch (IllegalArgumentException e) {
                return t.getPriority() + " " + e;
            }
            return "set";
        });
        line("executor", () -> {
            try (var e = Executors.newVirtualThreadPerTaskExecutor()) {
                var fs = new ArrayList<Future<Integer>>();
                for (int i = 0; i < 5; i++) {
                    int k = i;
                    fs.add(e.submit(() -> {
                        Thread.sleep(10 * k);
                        return k;
                    }));
                }
                int sum = 0;
                for (var f : fs) sum += f.get();
                return sum;
            }
        });
        line("park", () -> {
            Thread t = Thread.ofVirtual().start(LockSupport::park);
            while (t.getState() != Thread.State.WAITING) Thread.sleep(1);
            LockSupport.unpark(t);
            t.join();
            return t.getState();
        });
        line("interrupt", () -> {
            var q = new LinkedBlockingQueue<String>();
            Thread t = Thread.ofVirtual().start(() -> {
                try {
                    Thread.sleep(100000);
                } catch (InterruptedException e) {
                    q.add("woken " + Thread.currentThread().isInterrupted());
                }
            });
            t.interrupt();
            return q.take();
        });
        line("sync", () -> {
            Object l = new Object();
            int[] c = new int[1];
            var ts = new ArrayList<Thread>();
            for (int i = 0; i < 4; i++) ts.add(Thread.startVirtualThread(() -> {
                for (int j = 0; j < 10; j++) synchronized (l) {
                    c[0]++;
                    Thread.yield();
                }
            }));
            for (var t : ts) t.join();
            return c[0];
        });
        line("local", () -> {
            ThreadLocal<String> tl = ThreadLocal.withInitial(() -> "init");
            InheritableThreadLocal<String> in = new InheritableThreadLocal<>();
            in.set("mine");
            String[] s = new String[1];
            Thread.startVirtualThread(() -> {
                tl.set("x");
                s[0] = tl.get() + in.get();
            }).join();
            return s[0] + tl.get();
        });
        line("uncaught", () -> {
            String[] s = new String[1];
            Thread t = Thread.ofVirtual().uncaughtExceptionHandler((x, e) -> s[0] = "" + e).start(() -> {
                throw new IllegalStateException("no");
            });
            t.join();
            return s[0];
        });
        line("join timed", () -> {
            Thread t = Thread.ofVirtual().start(() -> {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) { }
            });
            boolean b = t.join(java.time.Duration.ofMillis(5));
            t.interrupt();
            return b + " " + t.join(java.time.Duration.ofSeconds(50));
        });
        line("factory", () -> {
            var f = Thread.ofVirtual().name("w-", 0).factory();
            return f.newThread(() -> { }).getName() + f.newThread(() -> { }).getName();
        });
        line("wait", () -> {
            Object l = new Object();
            boolean[] go = new boolean[1];
            Thread t = Thread.startVirtualThread(() -> {
                synchronized (l) {
                    while (!go[0]) try {
                        l.wait();
                    } catch (InterruptedException e) { }
                }
            });
            synchronized (l) {
                go[0] = true;
                l.notifyAll();
            }
            t.join();
            return "done";
        });
        line("lock", () -> {
            ReentrantLock l = new ReentrantLock();
            l.lock();
            Thread t = Thread.startVirtualThread(() -> {
                l.lock();
                l.unlock();
            });
            Thread.sleep(1);
            String s = l.hasQueuedThread(t) + " " + t.getState();
            l.unlock();
            t.join();
            return s;
        });
        return out.toString();
    }

    static int count;

    /** Two threads add without a lock. */
    public static Object lost() throws Exception {
        Thread a = Thread.startVirtualThread(() -> count++);
        Thread b = Thread.startVirtualThread(() -> count++);
        a.join();
        b.join();
        return count;
    }

    /** The JVM doesn't wait for a virtual thread. */
    public static Object left() {
        Thread.startVirtualThread(LockSupport::park);
        return "returned";
    }
}
