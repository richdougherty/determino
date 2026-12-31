import java.util.concurrent.atomic.AtomicReferenceArray;

/** Queues for one consumer, each used by two threads: at once, in turns, and with a lock. */
public class OneConsumer {
    interface Takes {
        Object poll();
    }

    /** Each of its fields is volatile, so there is no data race on any. */
    static class Ring implements Takes {
        final AtomicReferenceArray<Object> slots = new AtomicReferenceArray<>(4);
        volatile int head, tail;

        void offer(Object o) {
            slots.set(tail, o);
            tail = tail + 1;
        }

        public Object poll() {
            int at = head;
            Object o = slots.get(at);
            if (o == null) return null;
            slots.set(at, null);
            head = at + 1;
            return o;
        }
    }

    static class Locked extends Ring {
        public synchronized Object poll() { return super.poll(); }
    }

    static class Named extends Ring {}

    static Ring filled(Ring r) {
        r.offer("a");
        r.offer("b");
        return r;
    }

    static Thread takes(Takes from, String name) {
        Thread t = new Thread(() -> System.out.println(from.poll()), name);
        t.start();
        return t;
    }

    static int calls;

    static int next() { return ++calls; }

    public static void main(String[] args) throws Exception {
        Ring atOnce = filled(new Named()), inTurns = filled(new Ring()), locked = filled(new Locked()), guarded = filled(new Ring());
        Thread one = takes(atOnce, "one"), two = takes(atOnce, "two");
        one.join();
        two.join();
        takes(inTurns, "three").join();
        inTurns.poll();
        one = takes(locked, "four");
        two = takes(locked, "five");
        one.join();
        two.join();
        Takes both = () -> {
            synchronized (guarded) { return guarded.poll(); }
        };
        one = takes(both, "six");
        two = takes(both, "seven");
        one.join();
        two.join();
        one = new Thread(OneConsumer::next, "eight");
        one.start();
        next();
        one.join();
    }
}
