package examples;

import java.util.concurrent.locks.LockSupport;

/** {@code Thread.getState} through a thread's life: new, sleeping, parked, waiting, blocked, done. */
public final class ThreadStates {
    private ThreadStates() {}

    public static String states() throws InterruptedException {
        StringBuilder out = new StringBuilder();
        Object lock = new Object();
        Thread sleeper = new Thread(() -> {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        });
        Thread parker = new Thread(LockSupport::park);
        Thread waiter = new Thread(() -> {
            synchronized (lock) {
                try {
                    lock.wait();
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }
        });
        out.append(sleeper.getState());
        sleeper.start();
        parker.start();
        waiter.start();
        Thread.sleep(10); // Everyone else is blocked by now: virtual time only passes when they are.
        out.append(' ').append(sleeper.getState()).append(' ').append(parker.getState()).append(' ').append(waiter.getState());
        Thread blocked;
        synchronized (lock) {
            blocked = new Thread(() -> {
                synchronized (lock) {
                    lock.notify();
                }
            });
            blocked.start();
            Thread.sleep(10);
            out.append(' ').append(blocked.getState());
        }
        LockSupport.unpark(parker);
        sleeper.join();
        parker.join();
        waiter.join();
        blocked.join();
        out.append(' ').append(sleeper.getState());
        return out.toString();
    }
}
