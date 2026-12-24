package examples.release;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Edges of the run's threads and JVM-wide state as a JVM has them: timeouts and the deprecated thread methods, a
 * thread joining itself, uncaught-exception handlers, the thread group, the run's loader, and the defaults the program
 * sets staying in the run.
 */
public final class HostEdges {
    private HostEdges() {}

    /**
     * Thread methods as the JDK has them: a negative timeout is refused, and the deprecated stop, suspend and resume
     * throw UnsupportedOperationException on every supported JDK, with checkAccess doing nothing.
     */
    public static final class NegativeTimeouts {
        static String attempt(String what, Runnable r) {
            try {
                r.run();
                return what + "=ok";
            } catch (RuntimeException e) {
                return what + "=" + e.getClass().getSimpleName();
            }
        }

        public static void main(String[] args) throws Exception {
            Object lock = new Object();
            Thread t = new Thread(() -> {});
            t.start();
            t.join();
            System.out.println(attempt("sleep(-1)", () -> {
                try {
                    Thread.sleep(-1);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
            }));
            System.out.println(attempt("sleep(0)", () -> {
                try {
                    Thread.sleep(0);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
            }));
            System.out.println(attempt("join(-1)", () -> {
                try {
                    t.join(-1);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
            }));
            System.out.println(attempt("wait(-1)", () -> {
                synchronized (lock) {
                    try {
                        lock.wait(-1);
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                }
            }));
            System.out.println(attempt("notify unlocked", () -> lock.notify()));
            System.out.println(attempt("start twice", t::start));
            System.out.println(attempt("setDaemon started", () -> t.setDaemon(true)));
            System.out.println(attempt("stop", t::stop));
            System.out.println(attempt("suspend", t::suspend));
            System.out.println(attempt("resume", t::resume));
            System.out.println(attempt("checkAccess", t::checkAccess));
        }
    }

    /** A thread joining itself never returns on a JVM; a timed join on itself waits the time out. */
    public static final class JoinSelf {
        public static void main(String[] args) throws Exception {
            Thread self = Thread.currentThread();
            long t0 = System.nanoTime();
            self.join(50);
            System.out.println("timed self join took " + ((System.nanoTime() - t0) / 1_000_000) + "ms");
            self.join();
        }
    }

    /** The JVM-wide uncaught-exception handlers as the run sees them, and what the program sets stays in the run. */
    public static final class UncaughtHandlers {
        public static void main(String[] args) throws Exception {
            System.out.println("default=" + Thread.getDefaultUncaughtExceptionHandler());
            Thread t = new Thread(() -> {
                throw new RuntimeException("boom");
            });
            t.setUncaughtExceptionHandler((th, e) -> System.out.println("handler: " + e.getMessage()));
            t.start();
            t.join();
            Thread.setDefaultUncaughtExceptionHandler((th, e) -> System.out.println("default handler: " + e.getMessage()));
            Thread u = new Thread(() -> {
                throw new RuntimeException("bam");
            });
            u.start();
            u.join();
            System.out.println("default now set=" + (Thread.getDefaultUncaughtExceptionHandler() != null));
        }
    }

    /** The thread group's count is the run's threads, not the host JVM's. */
    public static final class ThreadGroupFacts {
        public static void main(String[] args) throws Exception {
            ThreadGroup g = Thread.currentThread().getThreadGroup();
            Thread[] all = new Thread[g.activeCount() * 2 + 4];
            int n = g.enumerate(all);
            int named = 0;
            for (int i = 0; i < n; i++) {
                if (all[i] != null) named++;
            }
            System.out.println("group=" + g.getName() + " parent=" + (g.getParent() == null ? "null" : g.getParent().getName())
                    + " active=" + (g.activeCount() > 0) + " enumerated=" + named + " daemon=" + g.isDaemon());
            ThreadGroup own = new ThreadGroup("own");
            Thread t = new Thread(own, () -> {});
            t.start();
            t.join();
            System.out.println("own active=" + own.activeCount() + " destroyed ok=" + attemptDestroy(own));
        }

        static String attemptDestroy(ThreadGroup g) {
            try {
                g.destroy();
                return "yes";
            } catch (IllegalThreadStateException e) {
                return "no";
            }
        }
    }

    /** The run's loader as reflection shows it. */
    public static final class LoaderFacts {
        public static void main(String[] args) throws Exception {
            ClassLoader l = LoaderFacts.class.getClassLoader();
            System.out.println("loader=" + l + " name=" + l.getName() + " parent=" + (l.getParent() == null ? "null" : l.getParent().getClass().getName())
                    + " parallel=" + l.isRegisteredAsParallelCapable() + " definedPackages=" + l.getDefinedPackages().length
                    + " unnamedModule=" + !LoaderFacts.class.getModule().isNamed() + " module=" + LoaderFacts.class.getModule()
                    + " codeSource=" + LoaderFacts.class.getProtectionDomain().getCodeSource()
                    + " resource=" + (LoaderFacts.class.getResource("/examples/final/LoaderFacts.class") != null)
                    + " desiredAssertion=" + LoaderFacts.class.desiredAssertionStatus()
                    + " sysLoader=" + (ClassLoader.getSystemClassLoader() == l) + " ctxLoader=" + (Thread.currentThread().getContextClassLoader() == l));
            Class<?> sys = ClassLoader.getSystemClassLoader().loadClass("examples.release.HostEdges$LoaderFacts");
            System.out.println("viaSystem=" + (sys == LoaderFacts.class) + " sysLoaderOfIt=" + sys.getClassLoader().getClass().getName());
            Class<?> platform = Class.forName("java.lang.String", false, ClassLoader.getPlatformClassLoader());
            System.out.println("string=" + platform.getName() + " sameAsLiteral=" + (platform == String.class));
        }
    }

    /** JVM-wide defaults the program sets: the run's while it runs, and the host's untouched after. */
    public static final class DefaultsLeak {
        public static void main(String[] args) {
            System.out.println("before=" + Locale.getDefault() + " " + TimeZone.getDefault().getID() + " " + System.getProperty("my.key"));
            Locale.setDefault(Locale.FRANCE);
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"));
            System.setProperty("my.key", "set");
            System.setOut(new PrintStream(new ByteArrayOutputStream(), true));
            System.setErr(new PrintStream(new ByteArrayOutputStream(), true));
            System.out.println("this line goes nowhere");
            System.err.println("nor this");
        }
    }

    /** What the next run sees: the defaults again, nothing of the run before. */
    public static final class DefaultsAfter {
        public static void main(String[] args) {
            System.out.println("after=" + Locale.getDefault() + " " + TimeZone.getDefault().getID() + " " + System.getProperty("my.key")
                    + " out=" + (System.out != null) + " err=" + (System.err != null) + " outWorks=" + works(System.out) + " errWorks=" + works(System.err));
            System.out.println("printed after");
            System.err.println("errated after");
        }

        static boolean works(PrintStream p) {
            return !p.checkError();
        }
    }
}
