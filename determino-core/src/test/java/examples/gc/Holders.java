package examples.gc;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.function.Supplier;

/** Ways of holding an object that aren't a field or an element of the program's own: does a collection leave it? */
public class Holders {
    public static class Payload implements Supplier<String> {
        @Override
        public String get() {
            return "payload";
        }
    }

    private static final ThreadLocal<Object> LOCAL = new ThreadLocal<>();
    private static final ThreadLocal<Object> INHERITED = new InheritableThreadLocal<>();
    private static Object held;

    private static WeakReference<Object> hold(String how) throws Exception {
        Payload p = new Payload();
        switch (how) {
            case "threadLocal" -> LOCAL.set(p);
            case "inheritable" -> INHERITED.set(p);
            case "removed" -> {
                LOCAL.set(p);
                LOCAL.remove();
            }
            case "initial" -> held = ThreadLocal.withInitial(p); // The JDK's code is given the sandbox's stand-in for p.
            case "bound" -> held = MethodHandles.lookup().bind(p, "get", MethodType.methodType(String.class));
            case "inserted" -> held = MethodHandles.insertArguments(MethodHandles.identity(Object.class), 0, p);
            case "wrapped" -> {
                MethodHandle bound = MethodHandles.insertArguments(MethodHandles.identity(Object.class), 0, p);
                held = MethodHandles.dropArguments(bound, 0, int.class);
            }
            default -> throw new IllegalArgumentException(how);
        }
        return new WeakReference<>(p);
    }

    public static String kept(String how) throws Exception {
        WeakReference<Object> w = hold(how);
        System.gc();
        String saw = w.get() == null ? "cleared" : "kept";
        Reference.reachabilityFence(held);
        return saw;
    }

    /** Another thread's thread-local: kept while that thread runs, not once it has ended. */
    public static String anotherThreads() throws Exception {
        WeakReference<?>[] w = new WeakReference<?>[1];
        Object lock = new Object();
        boolean[] go = new boolean[2];
        Thread t = new Thread(() -> {
            synchronized (lock) {
                Payload p = new Payload();
                LOCAL.set(p);
                w[0] = new WeakReference<>(p);
                p = null;
                go[0] = true;
                lock.notifyAll();
                while (!go[1]) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        });
        t.start();
        String running;
        synchronized (lock) {
            while (!go[0]) {
                lock.wait();
            }
            System.gc();
            running = w[0].get() == null ? "cleared" : "kept";
            go[1] = true;
            lock.notifyAll();
        }
        t.join();
        System.gc();
        return running + ", then " + (w[0].get() == null ? "cleared" : "kept");
    }

    /** What a thread inherited from the one that made it, before it starts: its maker has let go of it. */
    public static String notStarted() throws Exception {
        Thread[] t = new Thread[1];
        WeakReference<Object> w = maker(t);
        System.gc();
        String before = w.get() == null ? "cleared" : "kept";
        t[0].start();
        t[0].join();
        return before + ", " + held;
    }

    private static WeakReference<Object> maker(Thread[] t) {
        Payload p = new Payload();
        INHERITED.set(p);
        t[0] = new Thread(() -> held = ((Payload) INHERITED.get()).get());
        INHERITED.remove();
        return new WeakReference<>(p);
    }
}
