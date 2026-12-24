package examples.jdk;

/** Classes whose initialisers fail, each used twice, by a thread with a name: what the uses throw. */
public final class FailedInits {
    private FailedInits() {}

    private static final class Divides {
        static final int X = 1 / Integer.parseInt("0");
    }

    private static final class NoMessage {
        static final int X = thrown(new IllegalStateException());
    }

    private static final class WithACause {
        static final int X = thrown(new IllegalStateException("outer", new RuntimeException("inner")));
    }

    private static final class AnError {
        static final int X = thrown(new AssertionError("bad"));
    }

    private static final class ItsOwnError {
        static final int X = thrown(new ExceptionInInitializerError("own"));
    }

    private static final class SaysOtherwise {
        static final int X = thrown(new Renamed());
    }

    private static final class Renamed extends RuntimeException {
        @Override
        public String getMessage() {
            return "another message";
        }

        @Override
        public String toString() {
            return "another name";
        }
    }

    private static <T extends Throwable> int thrown(Throwable t) throws T {
        @SuppressWarnings("unchecked")
        T unchecked = (T) t;
        throw unchecked;
    }

    private interface Use {
        int get();
    }

    /** A JVM says this once: a class whose initialiser failed is never initialised again. */
    public static String usedTwice() throws InterruptedException {
        StringBuilder said = new StringBuilder();
        Thread t = new Thread(
                () -> {
                    Use[] uses = {
                        () -> Divides.X, () -> NoMessage.X, () -> WithACause.X, () -> AnError.X, () -> ItsOwnError.X,
                        () -> SaysOtherwise.X
                    };
                    for (Use use : uses) {
                        for (int i = 0; i < 2; i++) {
                            try {
                                said.append(use.get());
                            } catch (Throwable thrown) {
                                said.append(thrown).append(" <- ").append(thrown.getCause()).append('\n');
                            }
                        }
                    }
                },
                "user");
        t.start();
        t.join();
        return said.toString();
    }

    public static final class Constructed {
        static final int X = thrown(new IllegalStateException("constructed"));
    }

    public static final class Called {
        static final int X = thrown(new IllegalStateException("called"));

        public static void run() {}
    }

    /** The same by reflection, whose own exceptions are for what the constructor or method throws. */
    public static String byReflection() throws ReflectiveOperationException {
        StringBuilder said = new StringBuilder();
        for (int i = 0; i < 2; i++) {
            try {
                said.append(Constructed.class.getConstructor().newInstance());
            } catch (LinkageError | ReflectiveOperationException e) {
                said.append(e).append('\n');
            }
            try {
                said.append(Called.class.getMethod("run").invoke(null));
            } catch (LinkageError | ReflectiveOperationException e) {
                said.append(e).append('\n');
            }
        }
        return said.toString();
    }
}
