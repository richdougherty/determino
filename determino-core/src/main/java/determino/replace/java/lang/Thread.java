package determino.replace.java.lang;

import java.lang.Thread.UncaughtExceptionHandler;
import java.util.concurrent.ThreadFactory;

/**
 * Holds the guest's {@code Thread.Builder}, and nothing else: {@code java.lang.Thread} itself is the JDK's. The JDK's
 * builder interfaces are sealed and theirs make threads inside the JDK, so the run has its own of the same shape, which
 * {@code nz.rd.determino.internal.guest.ThreadBuilders} implements.
 */
public final class Thread {
    private Thread() {}

    /** The guest's {@code Thread.Builder}. */
    public interface Builder {
        Builder name(String name);

        Builder name(String prefix, long start);

        Builder inheritInheritableThreadLocals(boolean inherit);

        Builder uncaughtExceptionHandler(UncaughtExceptionHandler handler);

        java.lang.Thread unstarted(Runnable task);

        java.lang.Thread start(Runnable task);

        ThreadFactory factory();

        /** The guest's {@code Thread.Builder.OfPlatform}. */
        interface OfPlatform extends Builder {
            @Override
            OfPlatform name(String name);

            @Override
            OfPlatform name(String prefix, long start);

            @Override
            OfPlatform inheritInheritableThreadLocals(boolean inherit);

            @Override
            OfPlatform uncaughtExceptionHandler(UncaughtExceptionHandler handler);

            OfPlatform group(ThreadGroup group);

            OfPlatform daemon(boolean on);

            default OfPlatform daemon() {
                return daemon(true);
            }

            OfPlatform priority(int priority);

            OfPlatform stackSize(long stackSize);
        }

        /** The guest's {@code Thread.Builder.OfVirtual}. */
        interface OfVirtual extends Builder {
            @Override
            OfVirtual name(String name);

            @Override
            OfVirtual name(String prefix, long start);

            @Override
            OfVirtual inheritInheritableThreadLocals(boolean inherit);

            @Override
            OfVirtual uncaughtExceptionHandler(UncaughtExceptionHandler handler);
        }
    }
}
