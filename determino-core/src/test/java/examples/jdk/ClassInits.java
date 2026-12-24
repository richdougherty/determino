package examples.jdk;

/** Class initialisation (JLS 12.4.2) between threads: its lock, its deadlocks, and what escapes an initialiser early. */
public final class ClassInits {
    private ClassInits() {}

    static final class A {
        static final int X;

        static {
            X = B.Y + 1;
        }
    }

    static final class B {
        static final int Y;

        static {
            Y = A.X + 1;
        }
    }

    /**
     * Probe R8: {@code A}'s initialiser needs {@code B}, and {@code B}'s needs {@code A}. One thread starts at each:
     * if each gets its own class's lock first, each waits for the other's for ever. One at a time, the second sees
     * the first's class half done (recursive initialisation, within one thread, goes on).
     */
    public static String cycle() throws InterruptedException {
        int[] seen = new int[2];
        Thread a = new Thread(() -> seen[0] = A.X, "a");
        Thread b = new Thread(() -> seen[1] = B.Y, "b");
        a.start();
        b.start();
        a.join();
        b.join();
        return "A.X=" + seen[0] + " B.Y=" + seen[1];
    }

    /** One thread: the recursive initialisation sees the class it is in the middle of at its defaults. */
    public static String recursive() {
        return "B.Y=" + B2.Y + " A.X=" + A2.X;
    }

    static final class A2 {
        static final int X;

        static {
            X = B2.Y + 1;
        }
    }

    static final class B2 {
        static final int Y;

        static {
            Y = A2.X + 1;
        }
    }

    static final class Starter {
        static int value = 1;

        static {
            Thread t = new Thread(() -> value++, "helper");
            t.start();
            try {
                t.join(); // The helper needs this class, which isn't initialised until this returns.
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        }
    }

    /** An initialiser that starts a thread that uses its class, and joins it: a deadlock on every JVM. */
    public static String startsAndJoins() {
        return "value=" + Starter.value;
    }

    static final class Box {
        int value;
    }

    static final class Registry {
        static volatile Box last;
    }

    static final class Service {
        static final Box BOX = new Box();

        static {
            Registry.last = BOX; // Escapes before it is filled.
            BOX.value = 1;
        }
    }

    /** An initialiser that publishes its half-built state through another class: a reader can see it empty. */
    public static String escapes() throws InterruptedException {
        int[] seen = {-1};
        Thread reader = new Thread(() -> {
            Box b = Registry.last;
            seen[0] = b == null ? -1 : b.value;
        }, "reader");
        reader.start();
        int n = Service.BOX.value;
        reader.join();
        return "reader=" + seen[0] + " main=" + n;
    }

    static final class Broken {
        static final int VALUE = Integer.parseInt("not a number");
    }

    /** An initialiser that throws: ExceptionInInitializerError the first time, NoClassDefFoundError after, from any thread. */
    public static String failed() throws InterruptedException {
        StringBuilder out = new StringBuilder();
        Runnable use = () -> {
            try {
                out.append(Broken.VALUE);
            } catch (Throwable t) {
                synchronized (out) {
                    out.append(t.getClass().getSimpleName()).append(t.getCause() == null ? "" : "<" + t.getCause().getClass().getSimpleName() + ">").append(' ');
                }
            }
        };
        use.run();
        Thread t = new Thread(use, "t");
        t.start();
        t.join();
        return out.toString().trim();
    }

    /** {@code Class.forName} of one of java.util.logging's classes, initialised: the run's copy, not the host's. */
    public static String loggingByName() throws ClassNotFoundException {
        return Class.forName("java.util.logging.FileHandler", true, ClassInits.class.getClassLoader()).getSimpleName();
    }
}
