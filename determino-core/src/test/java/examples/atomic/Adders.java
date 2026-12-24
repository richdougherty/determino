package examples.atomic;

import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;

/** Atomic arrays and {@code LongAdder}: per-element atomics, and a counter whose sum is not a snapshot. */
public final class Adders {
    private Adders() {}

    /**
     * Element 0 is the data, element 1 the flag, both in one {@code AtomicIntegerArray}.
     *
     * @param store set, lazySet, setRelease, setOpaque or setPlain; @param load get, getAcquire, getOpaque or getPlain
     */
    public static int arrayPublish(String store, String load) throws InterruptedException {
        AtomicIntegerArray a = new AtomicIntegerArray(2);
        Thread writer = new Thread(() -> {
            a.setPlain(0, 42);
            switch (store) {
                case "set" -> a.set(1, 1);
                case "lazySet" -> a.lazySet(1, 1);
                case "setRelease" -> a.setRelease(1, 1);
                case "setOpaque" -> a.setOpaque(1, 1);
                default -> a.setPlain(1, 1);
            }
        }, "writer");
        writer.start();
        while (switch (load) {
            case "get" -> a.get(1);
            case "getAcquire" -> a.getAcquire(1);
            case "getOpaque" -> a.getOpaque(1);
            default -> a.getPlain(1);
        } == 0) {
            Thread.onSpinWait();
        }
        int seen = a.getPlain(0);
        writer.join();
        return seen;
    }

    /** Two threads bump different and shared elements: no update is lost. */
    public static String arrayCounter() throws InterruptedException {
        AtomicIntegerArray a = new AtomicIntegerArray(3);
        Thread t1 = new Thread(() -> {
            for (int i = 0; i < 3; i++) {
                a.incrementAndGet(0);
                a.getAndAdd(2, 1);
            }
        }, "t1");
        Thread t2 = new Thread(() -> {
            for (int i = 0; i < 3; i++) {
                a.incrementAndGet(1);
                a.accumulateAndGet(2, 1, Integer::sum);
            }
        }, "t2");
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        return a.toString();
    }

    /**
     * A write made long before a read (in virtual time) is visible to it: a worker updates a slot, the main thread
     * sleeps well past that and reads once. Only "1" is possible on any machine; {@code mode} is how the worker writes.
     */
    public static String visibleAfterSleep(String mode) throws InterruptedException {
        AtomicIntegerArray a = new AtomicIntegerArray(1);
        Thread worker = new Thread(() -> {
            switch (mode) {
                case "increment" -> a.incrementAndGet(0);
                case "lazySet" -> a.lazySet(0, 1);
                default -> a.setPlain(0, 1);
            }
            try {
                Thread.sleep(10_000); // still alive: no join, no thread-end drain
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        }, "worker");
        worker.setDaemon(true);
        worker.start();
        Thread.sleep(2000);
        return String.valueOf(a.getPlain(0));
    }

    /** An atomic array subclass with fields of its own (the shape of Netty's MpscAtomicIntegerArrayQueue). */
    static final class IndexedQueue extends AtomicIntegerArray {
        volatile long producerIndex;
        volatile long consumerIndex;

        IndexedQueue(int length) {
            super(length);
        }
    }

    /** Elements and the subclass's own fields are separate locations: element i is not field i. */
    public static String arraySubclassFields() throws InterruptedException {
        // Long enough that some element index equals each field's id (ids number every field the run has seen).
        IndexedQueue q = new IndexedQueue(1 << 14);
        AtomicIntegerArray a = q;
        for (int i = 4; i < a.length(); i++) {
            a.set(i, -1);
        }
        Thread producer = new Thread(() -> {
            for (int i = 0; i < 4; i++) {
                q.lazySet(i, 10 + i); // a release store: still buffered when producerIndex (field id 0 here) is read
                q.producerIndex = q.producerIndex + 1;
            }
        }, "producer");
        Thread consumer = new Thread(() -> {
            long sum = 0;
            while (q.consumerIndex < 4) {
                long c = q.consumerIndex;
                if (c < q.producerIndex) {
                    sum += q.get((int) c);
                    q.consumerIndex = c + 1;
                }
                Thread.yield();
            }
            q.set(0, (int) sum);
        }, "consumer");
        producer.start();
        consumer.start();
        producer.join();
        consumer.join();
        return "[" + q.get(0) + ", " + q.get(1) + ", " + q.get(2) + ", " + q.get(3) + "] p=" + q.producerIndex + " c=" + q.consumerIndex;
    }

    /** Publishing an object through an {@code AtomicReferenceArray} slot, then reading its plain field. */
    public static String referencePublish() throws InterruptedException {
        AtomicReferenceArray<int[]> slots = new AtomicReferenceArray<>(1);
        Thread writer = new Thread(() -> {
            int[] box = new int[1];
            box[0] = 42;
            slots.compareAndSet(0, null, box);
        }, "writer");
        writer.start();
        int[] box;
        while ((box = slots.getAcquire(0)) == null) {
            Thread.onSpinWait();
        }
        writer.join();
        return String.valueOf(box[0]);
    }

    volatile Object ref;

    /**
     * A field updater made by a surrogate {@code AtomicReferenceFieldUpdater.newUpdater}, which asks
     * {@code Reflection.getCallerClass()} who is calling (Netty's allocator makes one in a static
     * initialiser): two threads CAS the field from null; exactly one wins.
     */
    public static String fieldUpdater() throws InterruptedException {
        java.util.concurrent.atomic.AtomicReferenceFieldUpdater<Adders, Object> u =
                java.util.concurrent.atomic.AtomicReferenceFieldUpdater.newUpdater(Adders.class, Object.class, "ref");
        Adders a = new Adders();
        java.util.concurrent.atomic.AtomicInteger wins = new java.util.concurrent.atomic.AtomicInteger();
        Thread[] ts = new Thread[2];
        for (int i = 0; i < ts.length; i++) {
            String me = "t" + i;
            ts[i] = new Thread(() -> {
                if (u.compareAndSet(a, null, me)) {
                    wins.incrementAndGet();
                }
            });
            ts[i].start();
        }
        for (Thread t : ts) {
            t.join();
        }
        return "wins=" + wins.get() + " set=" + (a.ref != null);
    }

    /** Three threads add to a {@code LongAdder}; after joining them the sum is exact. */
    public static String adderCount() throws InterruptedException {
        LongAdder adder = new LongAdder();
        Thread[] ts = new Thread[3];
        for (int i = 0; i < ts.length; i++) {
            ts[i] = new Thread(() -> {
                for (int j = 0; j < 3; j++) {
                    adder.increment();
                }
            }, "t" + i);
            ts[i].start();
        }
        for (Thread t : ts) {
            t.join();
        }
        return "sum=" + adder.sum();
    }

    /**
     * Two threads each increment then decrement, so the true count is only ever 0, 1 or 2. A
     * concurrent {@code sum()} reads the base and the cells one at a time, so it can see an
     * increment's undo without the increment: a sum no execution ever held. It takes a thread
     * that saw no cells adding to the base after the reader read it, while the other thread's
     * (spuriously) failed CAS creates the cells that the first thread's decrement then lands in. The javadoc warns of
     * this ("not an atomic snapshot").
     */
    public static String adderSnapshot() throws InterruptedException {
        LongAdder adder = new LongAdder();
        Runnable work = () -> {
            adder.increment();
            adder.decrement();
        };
        Thread t1 = new Thread(work, "t1");
        Thread t2 = new Thread(work, "t2");
        t1.start();
        t2.start();
        long s = adder.sum();
        t1.join();
        t2.join();
        if (adder.sum() != 0) {
            return "final sum " + adder.sum();
        }
        return s < 0 || s > 2 ? "impossible sum " + s : "ok";
    }

    /**
     * Claiming a one-shot flag with {@code weakCompareAndSet} and no retry: correct on x86, where
     * it never fails spuriously, but on LL/SC hardware nobody may win.
     */
    public static String weakClaim() throws InterruptedException {
        java.util.concurrent.atomic.AtomicBoolean claimed = new java.util.concurrent.atomic.AtomicBoolean();
        int[] winners = new int[1];
        Runnable claim = () -> {
            if (claimed.weakCompareAndSetVolatile(false, true)) {
                synchronized (winners) {
                    winners[0]++;
                }
            }
        };
        Thread t1 = new Thread(claim, "t1");
        Thread t2 = new Thread(claim, "t2");
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        return "winners=" + winners[0];
    }
}
