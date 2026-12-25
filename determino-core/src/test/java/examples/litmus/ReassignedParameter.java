package examples.litmus;

import java.lang.invoke.VarHandle;

/** Methods that go on with another object in a parameter's local, on one path or in a loop's later rounds. */
public final class ReassignedParameter {
    private ReassignedParameter() {}

    private static final class Node {
        final Node next;
        int x;

        Node(Node next) {
            this.next = next;
        }
    }

    private static Node published;
    private static int count;

    /** The last node's value: read through the parameter, or through what was read as the next. */
    private static int last(Node n) {
        while (n.next != null) {
            n = n.next;
        }
        return n.x;
    }

    /**
     * A node read before it is published is read again through the reference that published it: what the second call reads
     * is after that, by its address, so {@code 0 0} can't be.
     */
    public static String readAgain() throws InterruptedException {
        Node b = new Node(null), a = new Node(b);
        published = null;
        Thread t = new Thread(() -> {
            b.x = 1;
            VarHandle.releaseFence();
            published = b;
        });
        t.start();
        int first = last(a);
        Node p = published;
        int second = p == null ? -1 : last(p);
        t.join();
        return first + " " + second;
    }

    private static void add(Object lock, boolean own) {
        if (own) {
            lock = new Object();
        }
        synchronized (lock) {
            count++;
        }
    }

    /** Two threads add under one lock, which the method would replace only if told to. */
    public static String sharedLock() throws InterruptedException {
        Object lock = new Object();
        count = 0;
        Thread t = new Thread(() -> add(lock, false));
        t.start();
        add(lock, false);
        t.join();
        return String.valueOf(count);
    }
}
