import java.util.concurrent.locks.LockSupport;

/** Thread.stop, suspend and resume, which JDK 17 still has: what a thread sees of them wherever it stands. */
@SuppressWarnings({"deprecation", "removal"})
public class Stops {
    interface Body {
        void run() throws Exception;
    }

    static volatile boolean begun, again, over;
    static volatile int count;
    static final Object lock = new Object(), other = new Object();

    static String flag() {
        return Thread.currentThread().isInterrupted() ? ", interrupted" : "";
    }

    static Thread starts(String name, Body body) {
        begun = false;
        Thread t = new Thread(() -> {
            try {
                body.run();
                System.out.println(name + " goes on" + flag());
            } catch (Throwable e) {
                System.out.println(name + ": " + e + flag());
            } finally {
                System.out.println(name + " leaves");
            }
        }, name);
        t.start();
        return t;
    }

    static void until(Thread t, Thread.State state) {
        while (t.getState() != state) {
            Thread.yield();
        }
    }

    static void counts() {
        begun = true;
        while (!over) {
            count++;
            Thread.yield();
        }
    }

    static void stops(Thread t, Thread.State state) throws Exception {
        until(t, state);
        t.stop();
        t.join();
        System.out.println(t.getState() + " " + t.isAlive());
    }

    static void stopped() throws Exception {
        Thread t = starts("runner", Stops::counts);
        while (!begun) {
            Thread.yield();
        }
        stops(t, Thread.State.RUNNABLE);
        stops(starts("sleeper", () -> Thread.sleep(100_000)), Thread.State.TIMED_WAITING);
        stops(starts("waiter", () -> {
            synchronized (lock) {
                try {
                    lock.wait();
                } finally {
                    System.out.println("has the lock: " + Thread.holdsLock(lock));
                }
            }
        }), Thread.State.WAITING);
        stops(starts("timed waiter", () -> {
            synchronized (lock) {
                lock.wait(100_000);
            }
        }), Thread.State.TIMED_WAITING);
        stops(starts("parked", LockSupport::park), Thread.State.WAITING);
        stops(starts("joiner", () -> Thread.currentThread().join()), Thread.State.WAITING);
        Thread blocked;
        synchronized (lock) {
            blocked = starts("blocked", () -> {
                synchronized (lock) {
                    System.out.println("blocked is in");
                }
            });
            until(blocked, Thread.State.BLOCKED);
            blocked.stop();
            System.out.println(blocked.getState());
        }
        blocked.join();
    }

    static void others() throws Exception {
        Thread early = new Thread(() -> System.out.println("early runs"));
        early.stop();
        early.start();
        early.join();
        System.out.println(early.getState() + " " + early.isAlive());
        early.stop();
        early.suspend();
        early.resume();
        Thread quiet = new Thread(() -> {
            begun = true;
            while (true) {
                Thread.yield();
            }
        });
        begun = false;
        quiet.start();
        while (!begun) {
            Thread.yield();
        }
        quiet.stop();
        quiet.join();
        System.out.println("quiet " + quiet.getState());
        Thread t = starts("self", () -> Thread.currentThread().stop());
        t.join();
        Thread twice = starts("twice", () -> {
            try {
                counts();
            } catch (ThreadDeath e) {
                System.out.println("first" + flag());
                again = true;
                counts();
            }
        });
        while (!begun) {
            Thread.yield();
        }
        twice.stop();
        while (!again) {
            Thread.yield();
        }
        twice.stop();
        twice.join();
    }

    static boolean moves() {
        int before = count;
        for (int i = 0; i < 20_000 && count == before; i++) {
            Thread.yield();
        }
        return count != before;
    }

    static void suspended() throws Exception {
        Thread t = starts("counter", Stops::counts);
        while (!begun) {
            Thread.yield();
        }
        System.out.println("moves: " + moves());
        t.suspend();
        t.suspend();
        System.out.println("moves: " + moves() + " " + t.getState() + " " + t.isAlive());
        t.resume();
        System.out.println("moves: " + moves());
        t.resume();
        t.suspend();
        over = true;
        t.join(20);
        System.out.println("alive: " + t.isAlive());
        t.resume();
        t.join();
        // One that waits is told, and goes on only when it may.
        Thread w = starts("told", () -> {
            synchronized (lock) {
                lock.wait();
            }
        });
        until(w, Thread.State.WAITING);
        w.suspend();
        synchronized (lock) {
            lock.notify();
        }
        w.join(20);
        System.out.println(w.isAlive());
        w.resume();
        w.join();
        Thread s = starts("itself", () -> Thread.currentThread().suspend());
        s.join(20);
        System.out.println(s.isAlive() + " " + s.getState());
        s.resume();
        s.join();
        // To stop one that is suspended wakes it.
        over = false;
        Thread both = starts("both", Stops::counts);
        while (!begun) {
            Thread.yield();
        }
        both.suspend();
        both.stop();
        both.join();
        Thread z = starts("sleeps on", () -> Thread.sleep(5));
        until(z, Thread.State.TIMED_WAITING);
        z.suspend();
        z.join(20);
        System.out.println(z.isAlive() + " " + z.getState());
        z.resume();
        z.join();
    }

    public static void main(String[] args) throws Exception {
        stopped();
        others();
        suspended();
        Thread.currentThread().stop();
        System.out.println("never");
    }
}
