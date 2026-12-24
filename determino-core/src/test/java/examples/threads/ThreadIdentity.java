package examples.threads;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** What makes a thread itself: what it inherits from its parent, its own start, its group's handler. */
public final class ThreadIdentity {
    private ThreadIdentity() {}

    static final InheritableThreadLocal<String> CONTEXT = new InheritableThreadLocal<>() {
        @Override
        protected String childValue(String parent) {
            return parent + "'";
        }
    };

    /**
     * The parent sets an inheritable value, makes a child, then changes it: the child has what was there when it was
     * made (through {@code childValue}). A thread made by another thread, started by the parent, has its maker's.
     */
    public static String inheritable() throws InterruptedException {
        List<String> seen = java.util.Collections.synchronizedList(new ArrayList<>());
        CONTEXT.set("p");
        Thread child = new Thread(() -> {
            seen.add("child=" + CONTEXT.get());
            Thread grandchild = new Thread(() -> seen.add("grandchild=" + CONTEXT.get()));
            grandchild.start();
            try {
                grandchild.join();
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        });
        CONTEXT.set("q");
        Thread[] other = new Thread[1];
        Thread maker = new Thread(() -> {
            CONTEXT.set("m");
            other[0] = new Thread(() -> seen.add("made=" + CONTEXT.get()));
        });
        maker.start();
        maker.join();
        child.start();
        child.join();
        other[0].start();
        other[0].join();
        Thread.ofPlatform().inheritInheritableThreadLocals(false).start(() -> seen.add("none=" + CONTEXT.get())).join();
        return String.join(" ", seen) + " parent=" + CONTEXT.get();
    }

    /** A thread whose class overrides {@code start}: its override runs, then the thread. */
    public static String ownStart() throws InterruptedException {
        List<String> seen = java.util.Collections.synchronizedList(new ArrayList<>());
        class Logged extends Thread {
            Logged(Runnable r) {
                super(r);
            }

            @Override
            public void start() {
                seen.add("start");
                super.start();
            }
        }
        Thread t = new Logged(() -> seen.add("run"));
        t.start();
        t.join();
        Logged u = new Logged(() -> seen.add("run2"));
        u.start(); // Through the subclass's own type.
        u.join();
        return String.join(" ", seen);
    }

    /**
     * A thread class's own {@code interrupt}: one that refuses (the JSR-166 TCK's FutureTask test, which simulates a
     * security manager), and one that logs and calls {@code super.interrupt()}, whose interrupt arrives.
     */
    public static String ownInterrupt() throws InterruptedException {
        List<String> seen = java.util.Collections.synchronizedList(new ArrayList<>());
        Thread refusing = new Thread(() -> { }) {
            @Override
            public void interrupt() {
                throw new SecurityException("no");
            }
        };
        try {
            refusing.interrupt();
            seen.add("interrupted");
        } catch (SecurityException e) {
            seen.add("refused");
        }
        seen.add("flag=" + refusing.isInterrupted());
        class Logged extends Thread {
            Logged(Runnable r) {
                super(r);
            }

            @Override
            public void interrupt() {
                seen.add("interrupt");
                super.interrupt();
            }
        }
        Thread t = new Logged(() -> {
            try {
                Thread.sleep(60_000);
                seen.add("slept");
            } catch (InterruptedException e) {
                seen.add("woken");
            }
        });
        t.start();
        while (t.getState() != Thread.State.TIMED_WAITING) {
            Thread.yield();
        }
        t.interrupt();
        t.join();
        return String.join(" ", seen);
    }

    /** A group overriding {@code uncaughtException}: used when the thread has no handler of its own. */
    public static String groupHandler() throws InterruptedException {
        List<String> seen = java.util.Collections.synchronizedList(new ArrayList<>());
        ThreadGroup g = new ThreadGroup("g") {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                seen.add("group:" + t.getName() + ":" + e.getMessage());
            }
        };
        Thread t = new Thread(g, () -> {
            throw new IllegalStateException("boom");
        }, "w");
        boolean groups = t.getUncaughtExceptionHandler() == g;
        t.start();
        t.join();
        Thread u = new Thread(g, () -> {
            throw new IllegalStateException("own");
        }, "v");
        u.setUncaughtExceptionHandler((th, e) -> seen.add("thread:" + th.getName() + ":" + e.getMessage()));
        u.start();
        u.join();
        seen.add("handler=" + groups);
        return String.join(" ", seen);
    }

    /** {@code newVirtualThreadPerTaskExecutor} and a virtual factory's threads run tasks. */
    public static String virtualExecutor() throws Exception {
        try (ExecutorService e = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<String> f = e.submit(() -> "task");
            String a = f.get();
            ExecutorService g = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("v-", 0).factory());
            String b = g.submit(() -> Thread.currentThread().getName()).get();
            g.shutdown();
            return a + " " + b;
        }
    }
}
