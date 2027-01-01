import java.util.concurrent.locks.LockSupport;

/** A thread whose wait ends while it is suspended: its state, and who can have the monitor meanwhile. */
@SuppressWarnings({"deprecation", "removal"})
public class Suspended {
    static final Object lock = new Object();

    static void until(Thread t, Thread.State state) {
        while (t.getState() != state) {
            Thread.yield();
        }
    }

    static void another() throws Exception {
        Thread other = new Thread(() -> {
            synchronized (lock) {
                System.out.println("another has the lock");
            }
        });
        other.start();
        other.join();
    }

    public static void main(String[] args) throws Exception {
        for (String ends : new String[] { "notified", "out of time", "interrupted" }) {
            Thread waiter = new Thread(() -> {
                synchronized (lock) {
                    try {
                        lock.wait(ends.equals("out of time") ? 50 : 100_000);
                        System.out.println("it goes on");
                    } catch (InterruptedException e) {
                        System.out.println(e);
                    }
                }
            });
            waiter.start();
            until(waiter, Thread.State.TIMED_WAITING);
            waiter.suspend();
            if (ends.equals("notified")) {
                synchronized (lock) {
                    lock.notify();
                }
            } else if (ends.equals("interrupted")) {
                waiter.interrupt();
            }
            waiter.join(150);
            System.out.println(ends + ": " + waiter.getState() + " " + waiter.isInterrupted());
            another();
            waiter.resume();
            waiter.join();
        }
        Thread enters = new Thread(() -> {
            synchronized (lock) {
                System.out.println("it is in");
            }
        });
        synchronized (lock) {
            enters.start();
            until(enters, Thread.State.BLOCKED);
            enters.suspend();
        }
        enters.join(50);
        System.out.println(enters.getState());
        another();
        enters.resume();
        enters.join();
        Thread parks = new Thread(LockSupport::park);
        parks.start();
        until(parks, Thread.State.WAITING);
        parks.suspend();
        LockSupport.unpark(parks);
        parks.join(50);
        System.out.println(parks.getState());
        parks.resume();
        parks.join();
    }
}
