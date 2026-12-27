import java.lang.ref.Cleaner;
import java.lang.ref.PhantomReference;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;

/** What a program sees of a collection. */
public class Cleared {
    static class Node {
        final String name;
        Object to;

        Node(String name, Object to) {
            this.name = name;
            this.to = to;
        }
    }

    static Node saved;
    static final List<String> finalized = new ArrayList<>();

    static class Finalized extends Node implements Cloneable {
        final CountDownLatch done;
        final boolean saves;

        Finalized(String name, Object to, CountDownLatch done, boolean saves) {
            super(name, to);
            this.done = done;
            this.saves = saves;
        }

        @Override
        protected void finalize() {
            finalized.add(name);
            if (saves) {
                saved = this;
            }
            done.countDown();
        }

        @Override
        protected Finalized clone() throws CloneNotSupportedException {
            return (Finalized) super.clone();
        }
    }

    static class Below extends Finalized {
        Below(CountDownLatch done) {
            super("below", null, done, false);
        }

        @Override
        protected void finalize() {}
    }

    static String of(Reference<?> r) {
        Object o = r.get();
        return o == null ? "cleared" : o instanceof Node n ? n.name : "there";
    }

    static void simple() throws Exception {
        ReferenceQueue<Object> queue = new ReferenceQueue<>();
        Node held = new Node("held", null);
        Node[] array = {new Node("in an array", null)};
        Supplier<String> captured = captured("captured");
        List<Reference<?>> all = new ArrayList<>();
        weak(all, queue, held, array, captured);
        System.gc();
        for (Reference<?> r : all) {
            System.out.print(of(r) + (r.refersTo(null) ? " (null)" : "") + "; ");
        }
        System.out.println();
        int queued = 0;
        while (queue.remove(queued < 4 ? 0 : 20) != null) {
            queued++;
        }
        System.out.println(queued + " queued, " + held.name + " " + array.length + " " + captured.get());
        Reference.reachabilityFence(all);
    }

    static Supplier<String> captured(String name) {
        Node n = new Node(name, null);
        kept = new WeakReference<>(n);
        return () -> n.name;
    }

    static WeakReference<Node> kept;

    static void weak(List<Reference<?>> all, ReferenceQueue<Object> queue, Node held, Node[] array, Supplier<?> c) {
        Node below = new Node("below", null);
        Node above = new Node("above", below);
        all.add(new WeakReference<>(above, queue));
        all.add(new WeakReference<>(above, queue));
        all.add(new WeakReference<>(below, queue));
        all.add(new WeakReference<>(held, queue));
        all.add(new WeakReference<>(array[0], queue));
        all.add(kept);
        all.add(new SoftReference<>(new Node("softly", null), queue));
        all.add(new PhantomReference<>(new Object(), queue));
        // Each leads to the other, and nobody to them; and a reference that nobody holds.
        Node one = new Node("one", null);
        one.to = new Node("other", one);
        all.add(new WeakReference<>(one));
        new WeakReference<>(new Node("not held", null), queue);
        // Below one that is reached softly.
        Node far = new Node("far", null);
        all.add(new SoftReference<>(new Node("softly too", far)));
        all.add(new WeakReference<>(far));
        // Of a reference whose object is another reference.
        all.add(new WeakReference<>(new WeakReference<>(held)));
    }

    /** What a finalizer's object leads to stays, but the weak references to it go. */
    static void finalizers() throws Exception {
        CountDownLatch done = new CountDownLatch(3);
        ReferenceQueue<Object> queue = new ReferenceQueue<>();
        List<Reference<?>> all = new ArrayList<>();
        finalizable(all, queue, done);
        System.gc();
        done.await();
        System.out.println(of(all.get(0)) + " " + of(all.get(1)) + " " + all.get(2).refersTo(null) + " " + all.get(3).refersTo(null));
        finalized.sort(null);
        System.out.println(finalized + ", saved " + saved.name + " that leads to " + ((Node) saved.to).name);
        Node inner = (Node) saved.to;
        System.out.println("the reference it leads to: " + of((Reference<?>) inner.to));
        inner = null;
        System.out.println(queue.poll() + "");
        saved = null;
        System.gc();
        System.out.println(queue.remove() == all.get(2) ? "the phantom one at last" : "another");
        System.out.println(finalized.size() + " finalized");
    }

    static void finalizable(List<Reference<?>> all, ReferenceQueue<Object> queue, CountDownLatch done) throws Exception {
        Node deep = new Node("deep", null);
        Node inner = new Node("inner", new WeakReference<>(deep));
        Finalized f = new Finalized("saved", inner, done, true);
        all.add(new WeakReference<>(f));
        all.add(new WeakReference<>(inner));
        all.add(new PhantomReference<>(f, queue));
        all.add(new WeakReference<>(deep));
        new Finalized("copied", null, done, false).clone();
        new Below(done);
    }

    static void cleaners() throws Exception {
        Cleaner cleaner = Cleaner.create();
        CountDownLatch done = new CountDownLatch(3);
        List<Integer> acted = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            int n = i;
            cleaner.register(new Object(), () -> {
                acted.add(n);
                done.countDown();
            });
        }
        Object held = new Object();
        Cleaner.Cleanable by = cleaner.register(held, () -> System.out.println("by hand"));
        by.clean();
        by.clean();
        System.gc();
        done.await();
        acted.sort(null);
        System.out.println(acted);
        Reference.reachabilityFence(held);
    }

    static void maps() throws Exception {
        WeakHashMap<Object, String> map = new WeakHashMap<>();
        Object held = new Object();
        map.put(held, "stays");
        for (int i = 0; i < 3; i++) {
            map.put(new Object(), "goes");
        }
        System.gc();
        while (map.size() > 1) {
            Thread.sleep(1);
        }
        System.out.println(map.values() + " " + map.containsKey(held));
    }

    static void byHand() throws Exception {
        ReferenceQueue<Object> queue = new ReferenceQueue<>();
        Object held = new Object();
        WeakReference<Object> r = new WeakReference<>(held, queue);
        System.out.println(r.enqueue() + " " + r.enqueue() + " " + (queue.poll() == r) + " " + r.get());
        WeakReference<Object> cleared = new WeakReference<>(held, queue);
        cleared.clear();
        System.gc();
        System.out.println(cleared.get() + " " + queue.remove(20));
    }

    /** A thread's own objects, and one that nobody started. */
    static void threads() throws Exception {
        CountDownLatch begun = new CountDownLatch(1), ends = new CountDownLatch(1);
        ThreadLocal<Object> local = new ThreadLocal<>();
        List<WeakReference<Object>> all = new ArrayList<>();
        Thread t = new Thread(() -> {
            Object mine = new Object();
            local.set(new Object());
            all.add(new WeakReference<>(mine));
            all.add(new WeakReference<>(local.get()));
            begun.countDown();
            try {
                ends.await();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            System.out.println(mine != null);
        });
        t.start();
        begun.await();
        all.add(new WeakReference<>(new Thread(() -> {})));
        System.gc();
        System.out.println(of(all.get(0)) + " " + of(all.get(1)) + " " + of(all.get(2)));
        ends.countDown();
        t.join();
        System.gc();
        System.out.println(of(all.get(0)) + " " + of(all.get(1)));
    }

    public static void main(String[] args) throws Exception {
        simple();
        finalizers();
        cleaners();
        maps();
        byHand();
        threads();
    }
}
