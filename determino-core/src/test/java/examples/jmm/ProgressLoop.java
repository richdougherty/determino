package examples.jmm;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicInteger;

/** A worker's loop that polls a plain flag, with one store of each kind in it. */
public final class ProgressLoop {
    private boolean stop;
    private volatile int progress;
    private int plain;
    private final AtomicInteger atomic = new AtomicInteger();
    private static final VarHandle PLAIN;

    static {
        try {
            PLAIN = MethodHandles.lookup().findVarHandle(ProgressLoop.class, "plain", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static String ended(ProgressLoop p, Runnable loop) throws InterruptedException {
        Thread t = new Thread(loop);
        t.start();
        p.stop = true;
        t.join();
        return "ended";
    }

    /** A worker that publishes its progress through a volatile field until a plain flag tells it to stop. */
    public static String run() throws Exception {
        ProgressLoop p = new ProgressLoop();
        return ended(p, () -> {
            int i = 0;
            while (!p.stop) {
                p.progress = ++i;
            }
        });
    }

    /** The same with a plain counter, which holds nothing back: a compiler may keep the flag in a register. */
    public static String plainCounter() throws Exception {
        ProgressLoop p = new ProgressLoop();
        return ended(p, () -> {
            int i = 0;
            while (!p.stop) {
                p.plain = ++i;
            }
        });
    }

    /** With a release store. */
    public static String release() throws Exception {
        ProgressLoop p = new ProgressLoop();
        return ended(p, () -> {
            int i = 0;
            while (!p.stop) {
                PLAIN.setRelease(p, ++i);
            }
        });
    }

    /** With an opaque store. */
    public static String opaque() throws Exception {
        ProgressLoop p = new ProgressLoop();
        return ended(p, () -> {
            int i = 0;
            while (!p.stop) {
                PLAIN.setOpaque(p, ++i);
            }
        });
    }

    /** With one of the JDK's atomics. */
    public static String atomic() throws Exception {
        ProgressLoop p = new ProgressLoop();
        return ended(p, () -> {
            int i = 0;
            while (!p.stop) {
                p.atomic.set(++i);
            }
        });
    }

    /** With a read-modify-write of one of the JDK's atomics. */
    public static String atomicAdd() throws Exception {
        ProgressLoop p = new ProgressLoop();
        return ended(p, () -> {
            int i = 0;
            while (!p.stop) {
                p.atomic.incrementAndGet();
                i++;
            }
        });
    }
}
