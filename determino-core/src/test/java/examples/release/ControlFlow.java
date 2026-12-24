package examples.release;

/**
 * A run's own control flow against the program's handlers: {@code System.exit} and a refusal must end the run as a
 * JVM would, whatever {@code catch (Throwable)} or {@code finally} the program has round them, and a thread the run
 * leaves behind must not run its handlers. Labels from a plain JVM.
 */
public final class ControlFlow {
    private ControlFlow() {}

    /** On a JVM, exit never returns: neither the catch nor the finally runs. */
    public static final class CatchAllExit {
        public static void main(String[] args) {
            try {
                System.out.println("before");
                System.exit(3);
            } catch (Throwable t) {
                System.out.println("caught " + t);
            } finally {
                System.out.println("finally");
            }
            System.out.println("after");
        }
    }

    /** A refusal ends the run where the call is made: the program can't catch its way out of it. */
    public static final class CatchAllUnsupported {
        public static void main(String[] args) {
            try {
                Runtime.getRuntime().exec("ls");
                System.out.println("ran");
            } catch (Throwable t) {
                System.out.println("caught " + t);
            } finally {
                System.out.println("finally");
            }
        }
    }

    /** Exit while another thread sleeps inside a handler: on a JVM, the process is gone before it wakes. */
    public static final class ExitWithSleepingThread {
        public static void main(String[] args) throws Exception {
            Thread t = new Thread(() -> {
                try {
                    Thread.sleep(60_000);
                    System.out.println("woke");
                } catch (Throwable e) {
                    System.out.println("thread caught " + e);
                } finally {
                    System.out.println("thread finally");
                }
            });
            t.start();
            Thread.sleep(10);
            System.out.println("exiting");
            System.exit(0);
        }
    }

    /** A shutdown hook that halts: the status is the halt's, and a hook that tries to exit changes nothing. */
    public static final class HaltInHook {
        public static void main(String[] args) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                System.out.println("hook one");
                Runtime.getRuntime().halt(7);
            }));
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    Runtime.getRuntime().exit(9); // A hook can't exit: IllegalStateException.
                    System.out.println("exit from hook returned");
                } catch (IllegalStateException e) {
                    System.out.println("hook two: " + e.getMessage());
                }
            }));
            System.out.println("main done");
        }
    }

    /** Adding a hook once the exit has begun is refused, as on a JVM. */
    public static final class AddHookLate {
        public static void main(String[] args) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("late ran")));
                    System.out.println("late added");
                } catch (IllegalStateException e) {
                    System.out.println("late: " + e.getMessage());
                }
            }));
            System.exit(0);
        }
    }

    /** The status a parent sees is the low eight bits. */
    public static final class Exit256 {
        public static void main(String[] args) {
            System.exit(args.length == 9 ? 1 : 256);
        }
    }

    /** An exit status out of the range a byte holds, negative. */
    public static final class ExitNegative {
        public static void main(String[] args) {
            System.exit(-1);
        }
    }
}
