import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.LockSupport;

/**
 * Virtual threads that wait for a monitor or on one, with a single carrier: in JDK 25 they leave it. The output is the
 * same in every order.
 */
public class Owned {
    static final Object MONITOR = new Object();
    static final List<String> SAID = new ArrayList<>();
    static boolean free;

    static void in(Thread t, Thread.State state) throws InterruptedException {
        while (t.getState() != state) {
            Thread.sleep(1);
        }
    }

    static String trace(Thread t) {
        StringBuilder names = new StringBuilder();
        for (StackTraceElement e : t.getStackTrace()) {
            names.append(' ').append(e.getMethodName());
        }
        return names.toString();
    }

    static synchronized void enters(String name) {
        SAID.add(name);
    }

    static void waits(long time) {
        synchronized (MONITOR) {
            synchronized (MONITOR) {
                try {
                    MONITOR.wait(time);
                    SAID.add("went on, " + Thread.holdsLock(MONITOR) + " " + Thread.currentThread().isInterrupted());
                } catch (InterruptedException e) {
                    SAID.add(e.getMessage() + ", " + Thread.holdsLock(MONITOR) + " "
                            + Thread.currentThread().isInterrupted());
                }
            }
            SAID.add("still " + Thread.holdsLock(MONITOR));
        }
        SAID.add("no more " + Thread.holdsLock(MONITOR));
    }

    static void says(String what) {
        System.out.println(what + ": " + SAID);
        SAID.clear();
    }

    /** One parks with the monitor; the other runs all the same, and waits for it. */
    static void parked() throws Exception {
        Thread holds = Thread.startVirtualThread(() -> {
            synchronized (MONITOR) {
                while (!free) {
                    LockSupport.park();
                }
                SAID.add("holds " + Thread.holdsLock(MONITOR));
            }
        });
        in(holds, Thread.State.WAITING);
        Thread wants = Thread.startVirtualThread(() -> {
            synchronized (MONITOR) {
                SAID.add("wants");
            }
        });
        in(wants, Thread.State.BLOCKED);
        System.out.println(trace(holds) + ";" + trace(wants));
        Thread.startVirtualThread(() -> free = true).join();
        LockSupport.unpark(holds);
        wants.join();
        says("parked");
    }

    /** Those that were blocked enter in the order in which they came. */
    static void blocked() throws Exception {
        List<Thread> all = new ArrayList<>();
        synchronized (Owned.class) {
            for (int i = 0; i < 5; i++) {
                String name = "v" + i;
                all.add(Thread.startVirtualThread(() -> enters(name)));
                in(all.get(i), Thread.State.BLOCKED);
            }
            System.out.println(trace(all.get(0)));
        }
        for (Thread t : all) {
            t.join();
        }
        says("blocked");
    }

    static void notified(int threads, boolean all) throws Exception {
        List<Thread> waiting = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            String name = "w" + i;
            waiting.add(Thread.startVirtualThread(() -> {
                synchronized (MONITOR) {
                    try {
                        MONITOR.wait();
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                    SAID.add(name);
                }
            }));
            in(waiting.get(i), Thread.State.WAITING);
        }
        System.out.println(trace(waiting.get(0)));
        synchronized (MONITOR) {
            if (all) {
                MONITOR.notifyAll();
            } else {
                for (Thread t : waiting) {
                    MONITOR.notify();
                }
            }
            for (Thread t : waiting) {
                in(t, Thread.State.BLOCKED);
            }
        }
        for (Thread t : waiting) {
            t.join();
        }
        says(all ? "all notified" : "one by one");
    }

    static void ended() throws Exception {
        Thread t = Thread.startVirtualThread(() -> waits(0));
        in(t, Thread.State.WAITING);
        t.interrupt();
        t.join();
        says("interrupted");

        t = Thread.startVirtualThread(() -> waits(5));
        t.join();
        says("out of time");

        t = Thread.startVirtualThread(() -> waits(1_000_000));
        in(t, Thread.State.TIMED_WAITING);
        synchronized (MONITOR) {
            MONITOR.notify();
            t.interrupt();
        }
        t.join();
        says("notified, then interrupted");

        t = Thread.startVirtualThread(() -> {
            Thread.currentThread().interrupt();
            waits(0);
        });
        t.join();
        says("interrupted before");
    }

    /** An exception leaves the synchronized method, and the one that is blocked gets in. */
    static synchronized void throwsWhenTold(CountDownLatch in, Object[] told) {
        in.countDown();
        while (told[0] == null) {
            LockSupport.park();
        }
        throw new IllegalStateException("told");
    }

    static void thrown() throws Exception {
        CountDownLatch in = new CountDownLatch(1);
        Object[] told = new Object[1];
        Thread t = Thread.startVirtualThread(() -> {
            try {
                throwsWhenTold(in, told);
            } catch (IllegalStateException e) {
                told[0] = e.getMessage();
            }
        });
        in.await();
        Thread wants = Thread.startVirtualThread(() -> enters("after it"));
        in(wants, Thread.State.BLOCKED);
        told[0] = "";
        LockSupport.unpark(t);
        wants.join();
        t.join();
        says(told[0].toString());
    }

    /** All that virtual threads do with one counter and one monitor to wait on. */
    static void many() throws Exception {
        int[] n = new int[2];
        List<Thread> all = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            int me = i;
            all.add(Thread.startVirtualThread(() -> {
                for (int j = 0; j < 4; j++) {
                    synchronized (n) {
                        while (n[0] % 6 != me) {
                            try {
                                n.wait(me % 2 * 3);
                            } catch (InterruptedException e) {
                                throw new AssertionError(e);
                            }
                        }
                        n[0]++;
                        Thread.yield();
                        n[1] += me;
                        n.notifyAll();
                    }
                }
            }));
        }
        for (Thread t : all) {
            t.join();
        }
        System.out.println(n[0] + " " + n[1]);
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("jdk.virtualThreadScheduler.parallelism", "1");
        System.setProperty("jdk.virtualThreadScheduler.maxPoolSize", "1");
        parked();
        blocked();
        notified(4, true);
        notified(3, false);
        ended();
        thrown();
        many();
    }
}
