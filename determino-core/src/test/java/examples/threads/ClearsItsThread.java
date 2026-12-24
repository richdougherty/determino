package examples.threads;

import java.lang.reflect.Field;
import sun.misc.Unsafe;

/**
 * A thread made as new for its next task the way thread pools do it, through {@code Unsafe}: its thread-locals and its
 * context class loader, set to null in the {@code Thread} itself.
 */
public class ClearsItsThread {
    private static final Unsafe U;

    static {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            U = (Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static final ThreadLocal<String> LOCAL = ThreadLocal.withInitial(() -> "new");
    private static final InheritableThreadLocal<String> INHERITED = new InheritableThreadLocal<>();

    private static void clear(Thread thread, String field) {
        try {
            U.putObject(thread, U.objectFieldOffset(Thread.class.getDeclaredField(field)), null);
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String facts() {
        return LOCAL.get() + " " + INHERITED.get() + " "
                + (Thread.currentThread().getContextClassLoader() == null ? "no loader" : "a loader");
    }

    /** What a thread finds after it cleared itself, and then what the thread that made it still has. */
    public static String clearsItself() throws InterruptedException {
        LOCAL.set("main's");
        INHERITED.set("main's");
        String[] found = new String[2];
        Thread worker = new Thread(() -> {
            LOCAL.set("worker's");
            found[0] = facts();
            clear(Thread.currentThread(), "threadLocals");
            clear(Thread.currentThread(), "inheritableThreadLocals");
            clear(Thread.currentThread(), "contextClassLoader");
            found[1] = facts();
        });
        worker.start();
        worker.join();
        return found[0] + "; " + found[1] + "; " + facts();
    }

    /** Another thread's thread-locals. */
    public static void clearsAnother() {
        Thread main = Thread.currentThread();
        new Thread(() -> clear(main, "threadLocals")).start();
    }

    /** Something else about itself. */
    public static void clearsItsName() {
        clear(Thread.currentThread(), "name");
    }
}
