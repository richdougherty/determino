import java.util.ArrayList;
import java.util.List;
import jdk.internal.vm.Continuation;
import jdk.internal.vm.ContinuationScope;

/** What virtual threads are made of: when a continuation can yield, and where it goes on. */
public class Resumes {
    static final ContinuationScope OUTER = new ContinuationScope("outer");
    static final ContinuationScope INNER = new ContinuationScope("inner");
    static final List<String> LOG = new ArrayList<>();
    static Runnable before;

    static class One extends Continuation {
        One(ContinuationScope scope, Runnable r) {
            super(scope, r);
        }

        @Override
        protected void onPinned(Pinned why) {
            LOG.add("refused: " + why);
        }
    }

    static class Initializes {
        static {
            before.run();
        }

        static void touch() {
        }
    }

    static void yields() {
        LOG.add("yields " + Continuation.yield(OUTER));
    }

    public static void reflected() {
        yields();
    }

    static long deep(int n, long v) {
        if (n == 0) {
            yields();
            return v;
        }
        double d = v * 0.5;
        return deep(n - 1, v + n) + (long) (d * 2);
    }

    static void runs(String what, Runnable r) {
        LOG.clear();
        One c = new One(OUTER, r);
        int times = 0;
        try {
            while (!c.isDone()) {
                c.run();
                times++;
            }
        } catch (Throwable t) {
            LOG.add(t.toString());
        }
        System.out.println(what + ": " + LOG + " " + times + " " + c.isDone());
    }

    static void unchecked(java.util.concurrent.Callable<?> c) {
        try {
            c.call();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    public static void main(String[] args) throws Exception {
        runs("plain", Resumes::yields);
        runs("deep", () -> LOG.add("" + deep(40, 1L << 40)));
        runs("in a block", () -> {
            synchronized (LOG) {
                yields();
            }
            yields();
        });
        runs("pinned", () -> {
            Continuation.pin();
            Continuation.pin();
            Continuation.unpin();
            synchronized (LOG) {
                yields();
            }
            Continuation.unpin();
            yields();
        });
        runs("unpinned", Continuation::unpin);
        before = Resumes::yields;
        runs("in an initializer", Initializes::touch);
        runs("by reflection", () -> unchecked(() -> Resumes.class.getMethod("reflected").invoke(null)));
        runs("with a throw", () -> {
            try {
                yields();
                throw new IllegalStateException("after it");
            } finally {
                LOG.add("finally");
            }
        });
        for (boolean held : new boolean[] {false, true}) {
            runs("one in another, held: " + held, () -> {
                One in = new One(INNER, () -> {
                    yields();
                    LOG.add("inner " + Continuation.yield(INNER));
                });
                while (!in.isDone()) {
                    if (held) {
                        synchronized (LOG) {
                            in.run();
                        }
                    } else {
                        in.run();
                    }
                    LOG.add("back");
                }
            });
        }

        // It goes on in another thread.
        LOG.clear();
        One c = new One(OUTER, () -> {
            String mine = Thread.currentThread().getName();
            yields();
            LOG.add(mine + " " + Thread.currentThread().getName());
        });
        c.run();
        for (StackTraceElement e : c.getStackTrace()) {
            System.out.println(e);
        }
        Thread t = new Thread(c::run, "other");
        t.start();
        t.join();
        System.out.println(LOG + " " + c.isDone() + " " + c.getStackTrace().length);
        try {
            Continuation.yield(OUTER);
        } catch (IllegalStateException e) {
            System.out.println(e.getMessage());
        }
    }
}
