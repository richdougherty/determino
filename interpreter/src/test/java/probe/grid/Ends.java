package probe.grid;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.LockSupport;

/**
 * Every way a monitor is let go, a wait ends, and a thread ends, against what must hold after. One line for each cell;
 * the threads hand over to each other through the monitor itself, so a real JVM gives one answer and is the judge.
 */
public class Ends {
    static StringBuilder log;

    static synchronized void say(String cell, Object what) {
        log.append(cell).append(": ").append(what).append('\n');
    }

    /** Whether another thread can take the monitor now. */
    static boolean free(Object lock) throws InterruptedException {
        boolean[] got = new boolean[1];
        Thread other = new Thread(() -> {
            synchronized (lock) {
                got[0] = true;
            }
        });
        if (Thread.holdsLock(lock)) {
            return false; // it would wait for ever
        }
        other.start();
        other.join();
        return got[0];
    }

    static String after(Object lock) throws InterruptedException {
        return "held " + Thread.holdsLock(lock) + ", free for another " + free(lock);
    }

    static int deep(Object lock, int n) {
        synchronized (lock) {
            return n == 0 ? 0 : 1 + deep(lock, n - 1);
        }
    }

    static int overflow(Object lock) {
        synchronized (lock) {
            return 1 + overflow(lock);
        }
    }

    static void thrower() {
        throw new IllegalStateException("from below");
    }

    // ---- the ways a monitor is let go ----
    static void monitors() throws Exception {
        Object lock = new Object();
        synchronized (lock) {
            say("in a block", "held " + Thread.holdsLock(lock));
        }
        say("the block's end", after(lock));
        ret(lock);
        say("return from inside", after(lock));
        try {
            synchronized (lock) {
                throw new IllegalStateException("x");
            }
        } catch (IllegalStateException e) {
            say("athrow inside", after(lock));
        }
        try {
            synchronized (lock) {
                thrower();
            }
        } catch (IllegalStateException e) {
            say("a callee throws", after(lock));
        }
        try {
            synchronized (lock) {
                Object nothing = null;
                nothing.hashCode();
            }
        } catch (NullPointerException e) {
            say("the machine throws (null)", after(lock));
        }
        try {
            synchronized (lock) {
                int[] a = new int[1];
                a[1] = 0;
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            say("the machine throws (index)", after(lock));
        }
        for (int i = 0; i < 2; i++) {
            synchronized (lock) {
                if (i == 0) {
                    continue;
                }
                break;
            }
        }
        say("continue and break", after(lock));
        synchronized (lock) {
            synchronized (lock) {
                say("taken twice", "held " + Thread.holdsLock(lock));
            }
            say("let go once of twice", "held " + Thread.holdsLock(lock));
        }
        say("let go twice", after(lock));
        say("taken a hundred deep", deep(lock, 100) + ", " + after(lock));
        try {
            overflow(lock);
        } catch (StackOverflowError e) {
            say("the stack overflows inside", after(lock));
        }
        try {
            synchronized ((Object) null) {
                say("a null monitor", "entered");
            }
        } catch (NullPointerException e) {
            say("a null monitor", "NullPointerException");
        }
        try {
            lock.notify();
        } catch (IllegalMonitorStateException e) {
            say("notify without the monitor", "IllegalMonitorStateException");
        }
        try {
            lock.wait(1);
        } catch (IllegalMonitorStateException e) {
            say("wait without the monitor", "IllegalMonitorStateException");
        }
    }

    static int ret(Object lock) {
        synchronized (lock) {
            return 1;
        }
    }

    // ---- the ways a wait ends ----
    static void waits() throws Exception {
        Object lock = new Object();
        Thread main = Thread.currentThread();
        // The helper can only do its part once main waits: it needs the monitor.
        Thread notifier = new Thread(() -> {
            synchronized (lock) {
                lock.notify();
            }
        });
        synchronized (lock) {
            notifier.start();
            lock.wait();
            say("wait ended by notify", "held " + Thread.holdsLock(lock) + ", interrupted " + main.isInterrupted());
        }
        notifier.join();
        Thread all = new Thread(() -> {
            synchronized (lock) {
                lock.notifyAll();
            }
        });
        synchronized (lock) {
            synchronized (lock) {
                all.start();
                lock.wait();
                say("wait ended by notifyAll, taken twice", "held " + Thread.holdsLock(lock));
            }
            say("after the inner block", "held " + Thread.holdsLock(lock));
        }
        all.join();
        say("after the outer block", after(lock));
        Thread interrupter = new Thread(() -> {
            synchronized (lock) {
                main.interrupt();
            }
        });
        synchronized (lock) {
            interrupter.start();
            try {
                lock.wait();
                say("wait ended by interrupt", "returned");
            } catch (InterruptedException e) {
                say("wait ended by interrupt", "InterruptedException, held " + Thread.holdsLock(lock) + ", interrupted " + main.isInterrupted());
            }
        }
        interrupter.join();
        main.interrupt();
        synchronized (lock) {
            try {
                lock.wait();
                say("wait, interrupted before", "returned");
            } catch (InterruptedException e) {
                say("wait, interrupted before", "InterruptedException, held " + Thread.holdsLock(lock) + ", interrupted " + main.isInterrupted());
            }
        }
        synchronized (lock) {
            lock.wait(20);
            say("wait ended by its time", "held " + Thread.holdsLock(lock) + ", interrupted " + main.isInterrupted());
        }
        main.interrupt();
        try {
            Thread.sleep(20);
            say("sleep, interrupted before", "returned");
        } catch (InterruptedException e) {
            say("sleep, interrupted before", "InterruptedException, interrupted " + main.isInterrupted());
        }
        main.interrupt();
        LockSupport.park();
        say("park, interrupted before", "returned, interrupted " + main.isInterrupted());
        say("Thread.interrupted", Thread.interrupted() + ", then " + main.isInterrupted());
        LockSupport.unpark(main);
        LockSupport.park();
        say("park with a permit", "returned");
        LockSupport.parkNanos(1_000_000);
        say("park with a time", "returned");
        // One that hasn't ended yet: a join of an ended thread doesn't ask for the interrupt (joinedInterrupted).
        CountDownLatch end = new CountDownLatch(1);
        Thread ends = new Thread(() -> {
            try {
                end.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        ends.start();
        main.interrupt();
        try {
            ends.join();
            say("join, interrupted before", "returned");
        } catch (InterruptedException e) {
            say("join, interrupted before", "InterruptedException, interrupted " + main.isInterrupted());
        }
        end.countDown();
        ends.join();
    }

    /** An interrupted thread joins one that may have ended by then: this was in {@link #waits} and had two answers on a real JVM. */
    public static Object joinedInterrupted() {
        Thread.currentThread().interrupt();
        Thread ended = new Thread(() -> { });
        ended.start();
        try {
            ended.join();
            return "returned";
        } catch (InterruptedException e) {
            return "InterruptedException";
        }
    }

    // ---- the ways a thread ends ----
    static void threads() throws Exception {
        Thread plain = new Thread(() -> { });
        say("before start", plain.getState() + ", alive " + plain.isAlive());
        plain.join();
        say("join before start", "returned");
        plain.start();
        plain.join();
        say("run returned", plain.getState() + ", alive " + plain.isAlive());
        try {
            plain.start();
            say("start again", "started");
        } catch (IllegalThreadStateException e) {
            say("start again", "IllegalThreadStateException");
        }
        Thread.UncaughtExceptionHandler before = Thread.getDefaultUncaughtExceptionHandler();
        Thread thrower = new Thread(() -> {
            throw new IllegalStateException("uncaught");
        });
        thrower.setUncaughtExceptionHandler((t, e) -> say("uncaught, the thread's handler", e.getMessage() + ", alive " + t.isAlive() + ", " + t.getState()));
        thrower.start();
        thrower.join();
        say("after an uncaught exception", thrower.getState() + ", alive " + thrower.isAlive());
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> say("uncaught, the default handler", e.getMessage()));
        Thread byDefault = new Thread(() -> {
            throw new IllegalStateException("uncaught too");
        });
        byDefault.start();
        byDefault.join();
        Thread handlerThrows = new Thread(() -> {
            throw new IllegalStateException("first");
        });
        handlerThrows.setUncaughtExceptionHandler((t, e) -> {
            say("uncaught, a handler that throws", e.getMessage());
            throw new IllegalStateException("from the handler");
        });
        handlerThrows.start();
        handlerThrows.join();
        say("after a handler that throws", handlerThrows.getState());
        Thread.setDefaultUncaughtExceptionHandler(before);
        Thread interrupted = new Thread(() -> Thread.currentThread().interrupt());
        interrupted.start();
        interrupted.join();
        say("ended with its interrupt set", "interrupted " + interrupted.isInterrupted());
        Object lock = new Object();
        Thread waiter = new Thread(() -> {
            synchronized (lock) {
                try {
                    lock.wait();
                } catch (InterruptedException e) {
                    say("a waiting thread, interrupted", "InterruptedException");
                }
            }
        });
        waiter.start();
        while (waiter.getState() != Thread.State.WAITING) {
            Thread.sleep(1);
        }
        say("a thread in wait", waiter.getState());
        waiter.interrupt();
        waiter.join();
        Thread holder = new Thread(() -> {
            synchronized (lock) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        synchronized (lock) {
            Thread blocked = new Thread(() -> {
                synchronized (lock) {
                    say("a thread that was blocked", "has the monitor");
                }
            });
            blocked.start();
            while (blocked.getState() != Thread.State.BLOCKED) {
                Thread.sleep(1);
            }
            say("a thread at a held monitor", blocked.getState());
            Thread sleeper = new Thread(() -> {
                try {
                    Thread.sleep(10_000);
                } catch (InterruptedException e) {
                    say("a sleeping thread, interrupted", "InterruptedException, interrupted " + Thread.currentThread().isInterrupted());
                }
            });
            sleeper.start();
            while (sleeper.getState() != Thread.State.TIMED_WAITING) {
                Thread.sleep(1);
            }
            say("a thread asleep", sleeper.getState());
            sleeper.interrupt();
            sleeper.join();
            while (blocked.isAlive()) {
                lock.wait(1); // lets the blocked one in
            }
        }
        Thread parked = new Thread(LockSupport::park);
        parked.start();
        while (parked.getState() != Thread.State.WAITING) {
            Thread.sleep(1);
        }
        say("a parked thread", parked.getState());
        LockSupport.unpark(parked);
        parked.join();
        say("after unpark", parked.getState());
    }

    public static Object run() throws Exception {
        log = new StringBuilder();
        monitors();
        waits();
        threads();
        return log.toString();
    }
}
