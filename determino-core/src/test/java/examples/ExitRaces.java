package examples;

import java.util.List;

/** Programs that exit while something else goes on: other threads, other exits, hooks that wait, exit or halt. */
public final class ExitRaces {
    private ExitRaces() {}

    public static final List<String> ALL = List.of(
            "daemonExits", "daemonExitsWithNoHook", "twoExits", "exitAndHalt", "hookHalts", "daemonHaltsAtTheEnd", "hookJoinsADaemon",
            "hookSleeps", "hookAddedInShutdown", "hookRemovedInShutdown", "virtualThreadExits");

    /** Programs whose exit never ends, on a JVM too: a hook waits for the exit it is part of, or for a lock its thread holds. */
    public static final List<String> HANG = List.of("hookExits", "exitInALockItsHookWants");

    private static Thread thread(boolean daemon, Runnable r) {
        Thread t = new Thread(r);
        t.setDaemon(daemon);
        return t;
    }

    private static Thread hook(Runnable r) {
        Thread t = new Thread(r);
        Runtime.getRuntime().addShutdownHook(t);
        return t;
    }

    private static void say(String s) {
        System.out.println(s);
    }

    public static void main(String[] args) throws Exception {
        Runtime runtime = Runtime.getRuntime();
        switch (args[0]) {
            case "daemonExits" -> {
                hook(() -> say("hook"));
                thread(true, () -> System.exit(5)).start();
            }
            case "daemonExitsWithNoHook" -> thread(true, () -> System.exit(5)).start();
            case "twoExits" -> {
                hook(() -> say("hook"));
                thread(false, () -> System.exit(1)).start();
                System.exit(2);
            }
            case "exitAndHalt" -> {
                hook(() -> say("hook"));
                thread(false, () -> System.exit(1)).start();
                runtime.halt(2);
            }
            case "hookHalts" -> {
                hook(() -> runtime.halt(9));
                System.exit(1);
            }
            case "daemonHaltsAtTheEnd" -> {
                hook(() -> say("hook"));
                thread(true, () -> runtime.halt(5)).start();
            }
            case "hookJoinsADaemon" -> {
                Thread worker = thread(true, () -> say("worker"));
                worker.start();
                hook(() -> {
                    try {
                        worker.join();
                    } catch (InterruptedException e) {
                        say("interrupted");
                    }
                    say("joined");
                });
                System.exit(3);
            }
            case "hookSleeps" -> {
                hook(() -> {
                    try {
                        Thread.sleep(1_000);
                    } catch (InterruptedException e) {
                        say("interrupted");
                    }
                    say("slept");
                });
                thread(true, () -> System.exit(5)).start();
                Thread.sleep(10);
            }
            case "hookAddedInShutdown" -> {
                hook(() -> say("hook"));
                thread(true, () -> {
                    try {
                        hook(() -> say("late hook"));
                        say("added");
                    } catch (IllegalStateException e) {
                        say("refused");
                    }
                }).start();
                System.exit(0);
            }
            case "hookRemovedInShutdown" -> {
                Thread hook = hook(() -> say("hook"));
                thread(true, () -> {
                    try {
                        say("removed " + runtime.removeShutdownHook(hook));
                    } catch (IllegalStateException e) {
                        say("refused");
                    }
                }).start();
                System.exit(0);
            }
            case "virtualThreadExits" -> {
                hook(() -> say("hook"));
                Thread.startVirtualThread(() -> System.exit(5));
            }
            case "hookExits" -> {
                hook(() -> System.exit(9));
                System.exit(1);
            }
            case "exitInALockItsHookWants" -> {
                Object lock = new Object();
                hook(() -> {
                    synchronized (lock) {
                        say("hook");
                    }
                });
                synchronized (lock) {
                    System.exit(4);
                }
            }
            default -> throw new IllegalArgumentException(args[0]);
        }
    }

    /** The same as a cluster's node. */
    public static void serve(String which) throws Exception {
        main(new String[] {which});
    }
}
