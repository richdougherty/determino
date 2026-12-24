/*
 * Derived from JCTools' MpscLinkedQueue (https://github.com/JCTools/JCTools), licensed under the
 * Apache License 2.0. Cut down and modified.
 */
package examples.queues;

import java.lang.reflect.Field;
import sun.misc.Unsafe;

/**
 * Vyukov's intrusive multi-producer single-consumer queue, as in JCTools' MpscLinkedQueue and
 * Netty's old MpscLinkedQueue, written against sun.misc.Unsafe the way they are.
 *
 * <p>A producer atomically swaps itself in as the tail, then links the previous tail to it with
 * an ordered (release) store; the consumer follows {@code next} pointers with volatile loads. The
 * gap between the swap and the link is real: a consumer can see the tail moved but no next yet,
 * and must treat that as "not there yet".
 */
public final class MpscLinkedQueue {
    public enum Bug {
        NONE,
        /** The previous tail is linked with a plain store: the consumer can see the node before its value. */
        PLAIN_LINK,
        /** The consumer follows next with a plain load: no acquire, so the value can be stale. */
        PLAIN_NEXT_READ,
        /** Producers read then write the tail instead of swapping it atomically: one producer's node is lost. */
        NON_ATOMIC_TAIL
    }

    private static final Unsafe U;
    private static final long TAIL;
    private static final long NEXT;

    static {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            U = (Unsafe) f.get(null);
            TAIL = U.objectFieldOffset(MpscLinkedQueue.class.getDeclaredField("tail"));
            NEXT = U.objectFieldOffset(Node.class.getDeclaredField("next"));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static final class Node {
        Object value; // Plain: published by the release store of the link to this node.
        volatile Node next;

        Node(Object value) {
            this.value = value;
        }
    }

    private final Bug bug;
    private volatile Node tail;
    private Node head; // Consumer only.

    public MpscLinkedQueue(Bug bug) {
        this.bug = bug;
        Node stub = new Node(null);
        head = stub;
        tail = stub;
    }

    public void offer(Object value) {
        Node node = new Node(value);
        Node prev;
        if (bug == Bug.NON_ATOMIC_TAIL) {
            prev = (Node) U.getObjectVolatile(this, TAIL);
            U.putObjectVolatile(this, TAIL, node);
        } else {
            prev = (Node) U.getAndSetObject(this, TAIL, node);
        }
        if (bug == Bug.PLAIN_LINK) {
            U.putObject(prev, NEXT, node);
        } else {
            U.putOrderedObject(prev, NEXT, node);
        }
    }

    /** Consumer only: null if empty (or a producer is between its swap and its link). */
    public Object poll() {
        Node next = bug == Bug.PLAIN_NEXT_READ ? (Node) U.getObject(head, NEXT) : (Node) U.getObjectVolatile(head, NEXT);
        if (next == null) {
            return null;
        }
        Object value = next.value;
        next.value = null;
        head = next;
        return value == null ? "?" : value;
    }

    /** Two producers send a1,a2 and b1,b2; one consumer takes four. Returns what it got. */
    public static String scenario(String bug) throws InterruptedException {
        MpscLinkedQueue q = new MpscLinkedQueue(Bug.valueOf(bug));
        Thread a = new Thread(() -> {
            q.offer("a1");
            q.offer("a2");
        }, "a");
        Thread b = new Thread(() -> {
            q.offer("b1");
            q.offer("b2");
        }, "b");
        StringBuilder got = new StringBuilder();
        Thread consumer = new Thread(() -> {
            for (int n = 0; n < 4; ) {
                Object e = q.poll();
                if (e == null) {
                    Thread.onSpinWait();
                    continue;
                }
                got.append(e).append(' ');
                n++;
            }
        }, "consumer");
        a.start();
        b.start();
        consumer.start();
        a.join();
        b.join();
        consumer.join();
        return order(got.toString().trim());
    }

    /** Each producer's items must arrive in order; the interleaving between them doesn't matter. */
    private static String order(String got) {
        String a = got.replaceAll("b\\d ?|\\? ?", "").trim();
        String b = got.replaceAll("a\\d ?|\\? ?", "").trim();
        boolean ok = a.equals("a1 a2") && b.equals("b1 b2") && !got.contains("?");
        return ok ? "ok" : got;
    }
}
