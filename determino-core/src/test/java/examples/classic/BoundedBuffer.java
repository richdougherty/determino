package examples.classic;

/**
 * The textbook bounded buffer on one monitor, with producers and consumers waiting on the same
 * condition queue.
 */
public final class BoundedBuffer {
    public enum Bug {
        NONE,
        /** notify() instead of notifyAll(): a producer can wake another producer, and everyone ends up waiting. */
        NOTIFY,
        /** if instead of while around wait(): woken but beaten to it, a consumer takes from an empty buffer. */
        IF_NOT_WHILE
    }

    private final Bug bug;
    private final Object[] items;
    private int head;
    private int count;

    public BoundedBuffer(int capacity, Bug bug) {
        this.items = new Object[capacity];
        this.bug = bug;
    }

    public synchronized void put(Object x) throws InterruptedException {
        if (bug == Bug.IF_NOT_WHILE) {
            if (count == items.length) {
                wait();
            }
        } else {
            while (count == items.length) {
                wait();
            }
        }
        items[(head + count) % items.length] = x;
        count++;
        wake();
    }

    public synchronized Object take() throws InterruptedException {
        if (bug == Bug.IF_NOT_WHILE) {
            if (count == 0) {
                wait();
            }
        } else {
            while (count == 0) {
                wait();
            }
        }
        Object x = items[head];
        items[head] = null;
        head = (head + 1) % items.length;
        count--;
        wake();
        return x == null ? "?" : x;
    }

    private void wake() {
        if (bug == Bug.NOTIFY) {
            notify();
        } else {
            notifyAll();
        }
    }

    /** Two producers and two consumers move six items through one slot. */
    public static String scenario(String bug) throws InterruptedException {
        BoundedBuffer buf = new BoundedBuffer(1, Bug.valueOf(bug));
        StringBuffer got = new StringBuffer();
        Runnable producer = () -> {
            for (int i = 0; i < 3; i++) {
                try {
                    buf.put("x");
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
            }
        };
        Runnable consumer = () -> {
            for (int i = 0; i < 3; i++) {
                try {
                    got.append(buf.take());
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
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
