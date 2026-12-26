package examples.classic;

import java.util.concurrent.atomic.AtomicReference;

/** Treiber's lock-free stack: the simplest CAS loop. */
public final class TreiberStack {
    public enum Bug {
        NONE,
        /** push reads the head, then sets it, without a CAS: concurrent pushes lose nodes. */
        NO_CAS,
        /** pop's CAS is replaced by a check-then-set: two pops can take the same node. */
        CHECK_THEN_SET_POP
    }

    private static final class Node {
        final Object value;
        Node next;

        Node(Object value) {
            this.value = value;
        }
    }

    private final Bug bug;
    private final AtomicReference<Node> head = new AtomicReference<>();

    public TreiberStack(Bug bug) {
        this.bug = bug;
    }

    public void push(Object value) {
        Node node = new Node(value);
        while (true) {
            Node h = head.get();
            node.next = h;
            if (bug == Bug.NO_CAS) {
                head.set(node);
                return;
            }
            if (head.compareAndSet(h, node)) {
                return;
            }
        }
    }

    public Object pop() {
        while (true) {
            Node h = head.get();
            if (h == null) {
                return null;
            }
            if (bug == Bug.CHECK_THEN_SET_POP) {
                if (head.get() == h) {
                    head.set(h.next);
                    return h.value;
                }
            } else if (head.compareAndSet(h, h.next)) {
                return h.value;
            }
        }
    }

    /** Two threads push two items each, then two threads pop until four items are gathered or none are left. */
    public static String scenario(String bug) throws InterruptedException {
        TreiberStack s = new TreiberStack(Bug.valueOf(bug));
        Thread a = new Thread(() -> {
            s.push("a1");
            s.push("a2");
        }, "a");
        Thread b = new Thread(() -> {
            s.push("b1");
            s.push("b2");
        }, "b");
        a.start();
        b.start();
        a.join();
        b.join();
        java.util.List<Object> popped = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        Runnable popper = () -> {
            Object v;
            while ((v = s.pop()) != null) {
                popped.add(v);
            }
        };
        Thread c = new Thread(popper, "c");
        Thread d = new Thread(popper, "d");
        c.start();
        d.start();
        c.join();
        d.join();
        java.util.List<String> sorted = new java.util.ArrayList<>();
        for (Object o : popped) {
            sorted.add((String) o);
        }
        java.util.Collections.sort(sorted);
        return String.join(" ", sorted);
    }
}
