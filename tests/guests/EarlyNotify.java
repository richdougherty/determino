import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/** One thread waits for what another says once: before it, or not. */
public class EarlyNotify {
    static final Object bell = new Object();
    static final ReentrantLock lock = new ReentrantLock();
    static final Condition open = lock.newCondition();

    static void rings() {
        synchronized (bell) {
            bell.notifyAll();
        }
    }

    static void listens() throws InterruptedException {
        synchronized (bell) {
            bell.wait();
        }
    }

    static void signals() {
        lock.lock();
        try {
            open.signal();
        } finally {
            lock.unlock();
        }
    }

    static void awaits() throws InterruptedException {
        lock.lock();
        try {
            open.await();
        } finally {
            lock.unlock();
        }
    }

    public static void main(String[] args) throws InterruptedException {
        switch (args[0]) {
            case "monitor" -> {
                Thread ringer = new Thread(EarlyNotify::rings, "ringer");
                ringer.start();
                ringer.join();
                listens();
            }
            case "condition" -> {
                Thread signaller = new Thread(EarlyNotify::signals, "signaller");
                signaller.start();
                signaller.join();
                awaits();
            }
            case "heard" -> {
                rings();
                Thread listener = new Thread(() -> {
                    try {
                        listens();
                        listens();
                    } catch (InterruptedException e) {
                        System.out.println(e);
                    }
                }, "listener");
                listener.start();
                while (listener.getState() != Thread.State.WAITING) {
                    Thread.sleep(1);
                }
                rings();
            }
            case "queue" -> {
                var queue = new LinkedBlockingQueue<String>();
                queue.add("a");
                System.out.println(queue.take());
                queue.take();
            }
            default -> throw new IllegalArgumentException(args[0]);
        }
    }
}
