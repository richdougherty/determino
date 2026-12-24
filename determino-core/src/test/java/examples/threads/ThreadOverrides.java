package examples.threads;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A Thread subclass overriding the Thread methods determino hooks: each override runs, called through a
 * {@code Thread} reference and the subclass's own, and its {@code super} call reaches Thread's. As on a JVM (the
 * labels are what a plain JVM gives). {@code join}, {@code isAlive}, {@code threadId}, {@code getName} and
 * {@code isVirtual} are final: no class can override them.
 */
public final class ThreadOverrides {
    private ThreadOverrides() {}

    static final List<String> SEEN = Collections.synchronizedList(new ArrayList<>());

    static class Own extends Thread {
        final Thread.UncaughtExceptionHandler own = (t, e) -> SEEN.add("own-handler:" + e.getMessage());

        Own(Runnable r) {
            super(r, "own");
        }

        @Override
        public boolean isInterrupted() {
            SEEN.add("isInterrupted");
            return super.isInterrupted();
        }

        @Override
        public State getState() {
            SEEN.add("getState");
            return super.getState();
        }

        @Override
        @SuppressWarnings("deprecation")
        public long getId() {
            SEEN.add("getId");
            return super.getId() + 1000;
        }

        @Override
        public StackTraceElement[] getStackTrace() {
            SEEN.add("getStackTrace");
            return super.getStackTrace();
        }

        @Override
        public void setUncaughtExceptionHandler(Thread.UncaughtExceptionHandler h) {
            SEEN.add("setHandler");
            super.setUncaughtExceptionHandler(h);
        }
    }

    /** One whose handler comes from its own getUncaughtExceptionHandler: the JVM asks it when the thread dies. */
    static class OwnHandler extends Thread {
        OwnHandler(Runnable r) {
            super(r, "own-handler");
        }

        @Override
        public Thread.UncaughtExceptionHandler getUncaughtExceptionHandler() {
            SEEN.add("getHandler");
            return (t, e) -> SEEN.add("given:" + e.getMessage());
        }
    }

    @SuppressWarnings("deprecation")
    public static String overrides() throws InterruptedException {
        SEEN.clear();
        Own own = new Own(() -> { });
        Thread t = own;
        long id = t.threadId();
        SEEN.add("id+1000=" + (t.getId() == id + 1000));
        SEEN.add("own.id+1000=" + (own.getId() == id + 1000));
        SEEN.add(String.valueOf(t.getState()));
        SEEN.add(String.valueOf(own.getState()));
        t.interrupt();
        SEEN.add("flag=" + t.isInterrupted());
        SEEN.add("flag=" + own.isInterrupted());
        SEEN.add("frames=" + t.getStackTrace().length);
        t.setUncaughtExceptionHandler(own.own);
        own.setUncaughtExceptionHandler(own.own);
        SEEN.add("handler=" + (t.getUncaughtExceptionHandler() == own.own));
        return String.join(" ", SEEN);
    }

    /** The thread's death asks its own getUncaughtExceptionHandler; so does a call through a Thread reference. */
    public static String dyingAsksItsOwnHandler() throws InterruptedException {
        SEEN.clear();
        Thread t = new OwnHandler(() -> {
            throw new IllegalStateException("boom");
        });
        Thread.UncaughtExceptionHandler h = t.getUncaughtExceptionHandler();
        h.uncaughtException(t, new IllegalStateException("asked"));
        t.start();
        t.join();
        return String.join(" ", SEEN);
    }

    /** A handler set through the subclass's override, then the thread dies: the handler takes it. */
    public static String handlerSetThroughAnOverride() throws InterruptedException {
        SEEN.clear();
        Own t = new Own(() -> {
            throw new IllegalStateException("boom");
        });
        ((Thread) t).setUncaughtExceptionHandler(t.own);
        t.start();
        t.join();
        return String.join(" ", SEEN);
    }

    /** A thread's own isInterrupted, asked by the thread itself through currentThread(). */
    public static String ownFlagAskedByItself() throws InterruptedException {
        SEEN.clear();
        Own t = new Own(() -> {
            Thread.currentThread().interrupt();
            SEEN.add("self=" + Thread.currentThread().isInterrupted());
        });
        t.start();
        t.join();
        return String.join(" ", SEEN);
    }

    public static void main(String[] args) throws Exception {
        System.out.println(overrides());
        System.out.println(dyingAsksItsOwnHandler());
        System.out.println(handlerSetThroughAnOverride());
        System.out.println(ownFlagAskedByItself());
    }
}
