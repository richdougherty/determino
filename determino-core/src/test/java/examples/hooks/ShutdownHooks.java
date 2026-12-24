package examples.hooks;

/**
 * Shutdown hooks: what runs when the program goes — {@code System.exit}, {@code Runtime.halt},
 * or the last non-daemon thread ending — and what they race with. Hooks print what they saw, so
 * a run's stdout tells the story; the sandbox runs hooks unless built with {@code shutdownHooks(false)}.
 */
public final class ShutdownHooks {
    private ShutdownHooks() {}

    static final class Holder {
        int v;
    }

    /** What the worker sets before anyone exits: a hook must see it. */
    static volatile boolean written;

    /** A non-daemon thread that never finishes on its own: killed when an exit's hooks are done. */
    private static Thread spinner() {
        Thread t = new Thread(() -> {
            while (!written) {
                // Spin.
            }
        }, "spinner");
        t.start();
        return t;
    }

    public static String scenario(String variant) throws InterruptedException {
        switch (variant) {
            case "EXIT" -> {
                spinner();
                Runtime.getRuntime().addShutdownHook(new Thread(
                        () -> System.out.print("hook saw written=" + written), "hook"));
                written = true;
                System.exit(3);
            }
            case "DAEMON_EXITS" -> {
                // The last thread that isn't a daemon ends while the hook runs, or first: the exit ends the program, or the hook
                // runs at its natural end. It runs once.
                Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.print("hook"), "hook"));
                Thread t = new Thread(() -> System.exit(3), "exits");
                t.setDaemon(true);
                t.start();
                return "main done";
            }
            case "HALT" -> {
                spinner();
                Runtime.getRuntime().addShutdownHook(new Thread(
                        () -> System.out.print("hook ran"), "hook"));
                written = true;
                Runtime.getRuntime().halt(4);
            }
            case "NATURAL" -> {
                Runtime.getRuntime().addShutdownHook(new Thread(
                        () -> System.out.print("hook ran at the natural end"), "hook"));
                Thread worker = new Thread(() -> System.out.print("worker "), "worker");
                worker.start();
                worker.join();
                return "main done";
            }
            case "REGISTERED_AS_OTHERS_END" -> {
                Thread registrar = new Thread(
                        () -> {
                            Thread other = Thread.currentThread();
                            Runtime.getRuntime().addShutdownHook(new Thread(
                                    () -> System.out.print("hook ran, registrar alive " + other.isAlive()), "hook"));
                            written = true;
                        },
                        "registrar");
                registrar.start();
                new Thread(() -> written = false, "other").start();
            }
            case "REGISTERED_BY_A_DAEMON" -> {
                Thread daemon = new Thread(
                        () -> Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.print("hook ran"), "hook")),
                        "daemon");
                daemon.setDaemon(true);
                daemon.start();
                return "main done";
            }
            case "REMOVE" -> {
                Thread hook = new Thread(() -> System.out.print("hook ran"), "hook");
                Runtime.getRuntime().addShutdownHook(hook);
                System.out.print("removed=" + Runtime.getRuntime().removeShutdownHook(hook) + " ");
                System.exit(0);
            }
            case "LATE" -> {
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    try {
                        Runtime.getRuntime().addShutdownHook(new Thread(() -> { }, "too-late"));
                        System.out.print("late hook accepted ");
                    } catch (IllegalStateException e) {
                        System.out.print("late hook rejected ");
                    }
                }, "hook"));
                System.exit(0);
            }
            case "EXIT_IN_HOOK" -> {
                Runtime.getRuntime().addShutdownHook(new Thread(
                        () -> System.exit(2), "exiting-hook"));
                Runtime.getRuntime().addShutdownHook(new Thread(
                        () -> System.out.print("other hook ran "), "other"));
                System.exit(0);
            }
            case "OFF" -> {
                // Used with shutdownHooks(false): registering and removing work, the hooks never run.
                Thread removed = new Thread(() -> System.out.print("removed hook ran "), "removed");
                Runtime.getRuntime().addShutdownHook(removed);
                Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.print("hook ran "), "hook"));
                boolean r = Runtime.getRuntime().removeShutdownHook(removed);
                try {
                    Runtime.getRuntime().addShutdownHook(removed == null ? null : new Thread(() -> { }, "hook2"));
                } catch (IllegalArgumentException e) {
                    System.out.print("unexpected ");
                }
                System.out.print("removed=" + r + " ");
                return "added";
            }
            case "TWO_HOOKS", "TWO_HOOKS_MINUS_ONE" -> {
                // Both run, whichever finishes first, and the exit status is whatever was asked.
                Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.print("A "), "hookA"));
                Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.print("B "), "hookB"));
                System.exit(variant.equals("TWO_HOOKS") ? 0 : -1);
            }
            case "REGISTRAR" -> {
                // A thread registers a hook after a plain write; main never joins it. The JDK's
                // hooks lock makes the write happen-before the hook.
                Thread registrar = new Thread(() -> {
                    Holder h = new Holder();
                    h.v = 42;
                    Runtime.getRuntime().addShutdownHook(new Thread(
                            () -> System.out.print(h.v == 42 ? "ok" : "stale " + h.v), "hook"));
                }, "registrar");
                registrar.start();
                return "main done";
            }
            case "DUPLICATE" -> {
                Thread hook = new Thread(() -> System.out.print("ran "), "hook");
                Runtime.getRuntime().addShutdownHook(hook);
                try {
                    Runtime.getRuntime().addShutdownHook(hook);
                    System.out.print("duplicate accepted ");
                } catch (IllegalArgumentException e) {
                    System.out.print("duplicate rejected ");
                }
                try {
                    Runtime.getRuntime().addShutdownHook(null);
                    System.out.print("null accepted ");
                } catch (NullPointerException e) {
                    System.out.print("null rejected ");
                }
                return "main done";
            }
            default -> throw new IllegalArgumentException(variant);
        }
        return "unreachable";
    }
}
