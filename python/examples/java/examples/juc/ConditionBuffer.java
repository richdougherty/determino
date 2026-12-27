package examples.juc;

import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/** The bounded buffer from Java Concurrency in Practice: a ReentrantLock with notFull/notEmpty conditions. */
public final class ConditionBuffer {
    public enum Bug {
        NONE,
        /** put() signals notFull instead of notEmpty: consumers are never woken. */
        WRONG_CONDITION,
        /** One condition for both, and signal() rather than signalAll(): a producer can wake a producer. */
        ONE_CONDITION_SIGNAL,
        /** if instead of while around await(): a woken consumer can find another got there first. */
        IF_NOT_WHILE
    }

    private final Bug bug;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition notFull = lock.newCondition();
    private final Condition notEmpty;
    private final Object[] items;
    private int head;
    private int count;

    ConditionBuffer(int capacity, Bug bug) {
        this.items = new Object[capacity];
        this.bug = bug;
        this.notEmpty = bug == Bug.ONE_CONDITION_SIGNAL ? notFull : lock.newCondition();
    }

    void put(Object x) throws InterruptedException {
        lock.lock();
        try {
            while (count == items.length) {
                notFull.await();
            }
            items[(head + count) % items.length] = x;
            count++;
            if (bug == Bug.WRONG_CONDITION) {
                notFull.signal();
            } else {
                notEmpty.signal();
            }
        } finally {
            lock.unlock();
        }
    }

    Object take() throws InterruptedException {
        lock.lock();
        try {
            if (bug == Bug.IF_NOT_WHILE) {
                if (count == 0) {
                    notEmpty.await();
                }
            } else {
                while (count == 0) {
                    notEmpty.await();
                }
            }
            Object x = items[head];
            items[head] = null;
            head = (head + 1) % items.length;
            count--;
            notFull.signal();
            return x == null ? "?" : x;
        } finally {
            lock.unlock();
        }
    }

    /** Two producers and two consumers move six items through one slot. */
    public static String scenario(String bug) throws InterruptedException {
        ConditionBuffer buf = new ConditionBuffer(1, Bug.valueOf(bug));
        StringBuffer got = new StringBuffer();
        Runnable producer = () -> {
            for (int i = 0; i < 3; i++) {
                try {
                    buf.put("x");
                } catch (InterruptedException e) {
                    return;
                }
            }
        };
        Runnable consumer = () -> {
            for (int i = 0; i < 3; i++) {
                try {
                    got.append(buf.take());
                } catch (InterruptedException e) {
                    return;
                }
            }
        };
        Thread[] threads = {new Thread(producer, "p1"), new Thread(producer, "p2"), new Thread(consumer, "c1"), new Thread(consumer, "c2")};
        for (Thread t : threads) {
            t.start();
        }
        for (Thread t : threads) {
            t.join();
        }
        return got.toString();
    }
}
