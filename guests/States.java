import java.util.concurrent.locks.LockSupport;

/** What Thread.getState() says of a thread that waits in each of the ways there are. */
public class States {
    static final Object MONITOR = new Object();

    static Thread started(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.start();
        return t;
    }

    static void until(Thread t, Thread.State s) {
        while (t.getState() != s) {
            Thread.onSpinWait();
        }
        System.out.println(t.getName() + ": " + s);
    }

    static void waits(long millis) {
        synchronized (MONITOR) {
            try {
                MONITOR.wait(millis);
            } catch (InterruptedException e) {
                System.out.println("interrupted: " + Thread.currentThread().getState());
            }
        }
    }

    static synchronized void enters() {
    }

    public static void main(String[] args) throws Exception {
        Thread t = new Thread(() -> waits(0), "waits");
        System.out.println("new: " + t.getState());
        t.start();
        until(t, Thread.State.WAITING);
        synchronized (MONITOR) {
            MONITOR.notify();
            System.out.println("notified: " + t.getState());
        }
        t.join();
        System.out.println("over: " + t.getState());

        t = started("waits for a time", () -> waits(1_000_000_000));
        until(t, Thread.State.TIMED_WAITING);
        synchronized (MONITOR) {
            t.interrupt();
            until(t, Thread.State.BLOCKED);
        }
        t.join();

        synchronized (MONITOR) {
            t = started("wants a monitor", () -> {
                synchronized (MONITOR) {
                    Thread.onSpinWait();
                }
            });
            until(t, Thread.State.BLOCKED);
        }
        t.join();
        synchronized (States.class) {
            t = started("wants a method's monitor", States::enters);
            until(t, Thread.State.BLOCKED);
        }
        t.join();

        t = started("parks", LockSupport::park);
        until(t, Thread.State.WAITING);
        LockSupport.unpark(t);
        t.join();
        t = started("parks for a time", () -> LockSupport.parkNanos(1L << 60));
        until(t, Thread.State.TIMED_WAITING);
        LockSupport.unpark(t);
        t.join();

        t = started("sleeps", () -> {
            try {
                Thread.sleep(1_000_000_000);
            } catch (InterruptedException e) {
                System.out.println("woken: " + Thread.currentThread().getState());
            }
        });
        until(t, Thread.State.TIMED_WAITING);
        t.interrupt();
        t.join();
    }
}
