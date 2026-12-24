package examples.threads;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * What a program sees of thread groups: its main thread in "main", under "system"; a group's threads and subgroups;
 * what a new thread takes from the thread that makes it (group, daemon, priority, capped by its group); an exception
 * nobody handled going up the groups to the default handler, or printed to System.err. The labels are a plain JVM's
 * ({@link #main}).
 */
public final class ThreadGroups {
    private ThreadGroups() {}

    static final Object LOCK = new Object();
    static boolean released;

    static void await() {
        synchronized (LOCK) {
            while (!released) {
                try {
                    LOCK.wait();
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
            }
        }
    }

    static String names(Thread[] ts, int n) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            names.add(ts[i].getName());
        }
        Collections.sort(names);
        return String.join(",", names);
    }

    public static String groups() throws InterruptedException {
        List<String> out = new ArrayList<>();
        Thread me = Thread.currentThread();
        ThreadGroup main = me.getThreadGroup();
        ThreadGroup system = main.getParent();
        out.add(main.getName() + "<" + system.getName() + "<" + system.getParent());
        out.add("max=" + main.getMaxPriority() + " prio=" + me.getPriority() + " daemon=" + me.isDaemon());
        out.add("handler=group:" + (me.getUncaughtExceptionHandler() == main));
        ThreadGroup g = new ThreadGroup("g");
        out.add("g<main:" + (g.getParent() == main) + " g.max=" + g.getMaxPriority() + " parentOf=" + main.parentOf(g));
        g.setMaxPriority(3);
        Thread[] child = new Thread[1];
        Thread a = new Thread(g, () -> {
            child[0] = new Thread(ThreadGroups::await, "b"); // No group given: its maker's.
            child[0].start();
            await();
        }, "a");
        out.add("a.group=g:" + (a.getThreadGroup() == g) + " a.prio=" + a.getPriority());
        Thread free = new Thread(ThreadGroups::await, "c");
        out.add("c.group=main:" + (free.getThreadGroup() == main));
        a.start();
        free.start();
        while (child[0] == null || child[0].getState() != Thread.State.WAITING || a.getState() != Thread.State.WAITING
                || free.getState() != Thread.State.WAITING) {
            Thread.yield();
        }
        out.add("b.group=g:" + (child[0].getThreadGroup() == g) + " b.prio=" + child[0].getPriority());
        Thread[] all = new Thread[10];
        out.add("main.active=" + main.activeCount() + " g.active=" + g.activeCount() + " Thread.active=" + Thread.activeCount());
        out.add("main.threads=" + names(all, main.enumerate(all)) + " g.threads=" + names(all, g.enumerate(all))
                + " main.own=" + names(all, main.enumerate(all, false)) + " Thread.enumerate=" + names(all, Thread.enumerate(all)));
        ThreadGroup[] groups = new ThreadGroup[4];
        int ng = main.enumerate(groups);
        out.add("main.groups=" + main.activeGroupCount() + ":" + (ng > 0 ? groups[0].getName() : "-"));
        synchronized (LOCK) {
            released = true;
            LOCK.notifyAll();
        }
        a.join();
        child[0].join();
        free.join();
        out.add("ended.group=" + a.getThreadGroup() + " ended.handler=" + a.getUncaughtExceptionHandler());
        out.add("g.active.after=" + g.activeCount());
        return String.join(" ", out);
    }

    /** What a new thread takes from the thread that makes it: daemon, and priority (capped by its group). */
    public static String inherits() throws InterruptedException {
        List<String> out = Collections.synchronizedList(new ArrayList<>());
        Thread me = Thread.currentThread();
        me.setPriority(7);
        out.add("prio=" + new Thread(() -> { }).getPriority());
        me.setPriority(Thread.NORM_PRIORITY);
        Thread d = new Thread(() -> {
            Thread c = new Thread(() -> { });
            out.add("child.daemon=" + c.isDaemon() + " child.prio=" + c.getPriority());
        });
        d.setDaemon(true);
        d.setPriority(8);
        d.start();
        d.join();
        out.add("plain.daemon=" + new Thread(() -> { }).isDaemon());
        return String.join(" ", out);
    }

    /** The JSR-166 TCK's ThreadTest.testGetAndSetUncaughtExceptionHandler. */
    public static String handlerIsTheGroup() {
        Thread current = Thread.currentThread();
        ThreadGroup tg = current.getThreadGroup();
        Thread.UncaughtExceptionHandler eh = (t, e) -> { };
        boolean before = tg == current.getUncaughtExceptionHandler();
        current.setUncaughtExceptionHandler(eh);
        boolean set = eh == current.getUncaughtExceptionHandler();
        current.setUncaughtExceptionHandler(null);
        boolean after = tg == current.getUncaughtExceptionHandler();
        return before + " " + set + " " + after;
    }

    /**
     * An exception nobody handled: up the groups to the default handler; the group's handler, asked directly, the
     * same; with no default handler, printed to System.err as the JVM prints it.
     */
    public static String uncaught() throws InterruptedException {
        List<String> out = Collections.synchronizedList(new ArrayList<>());
        ThreadGroup g = new ThreadGroup("g");
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> out.add("default:" + t.getName() + ":" + e.getMessage()));
        Thread a = new Thread(g, () -> {
            throw new IllegalStateException("one");
        }, "a");
        a.start();
        a.join();
        Thread b = new Thread(g, () -> { }, "b");
        b.getUncaughtExceptionHandler().uncaughtException(b, new IllegalStateException("asked"));
        g.uncaughtException(b, new IllegalStateException("group"));
        Thread.setDefaultUncaughtExceptionHandler(null);
        java.io.PrintStream err = System.err;
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(bytes, true));
        try {
            Thread c = new Thread(g, () -> {
                throw new IllegalStateException("printed");
            }, "c");
            c.start();
            c.join();
        } finally {
            System.setErr(err);
        }
        out.add("err:" + bytes.toString().lines().findFirst().orElse("nothing"));
        return String.join(" ", out);
    }

    public static void main(String[] args) throws Exception {
        System.out.println(groups());
        System.out.println(inherits());
        System.out.println(handlerIsTheGroup());
        System.out.println(uncaught());
        System.out.println(Arrays.toString(args));
    }
}
