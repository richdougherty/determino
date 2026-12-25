package nz.rd.determino.interp.gc;

import nz.rd.determino.interp.vm.Klass;
import nz.rd.determino.interp.Unmodelled;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import nz.rd.determino.interp.vm.Arr;
import nz.rd.determino.interp.vm.Machine;
import nz.rd.determino.interp.vm.Obj;
import nz.rd.determino.interp.vm.Ref;

/**
 * What a program can see of a collector (the spec's java-collection.md): a reference object whose referent nothing
 * strong reaches may be cleared, and when is not the program's to say.
 *
 * <p>A collection finds what is strongly reachable from the roots: every thread's frames, the statics, the interned
 * strings, what the machine holds, and the values of accesses that the processor has not finished. It then clears
 * each weak and phantom reference to anything else and hands those that were made with a queue to the queue. When it
 * happens is the chooser's: where the program asks (System.gc), or, in a {@link nz.rd.determino.interp.World} with
 * collections, at any point (vm.Events says at which points it is offered).
 *
 * <p>The heap may have a size (World.heap, in bytes; our count: 16 for an object or array and 8 for each field or
 * element, 1, 2 or 4 for the smaller primitives' elements). An allocation that would pass it collects; if that is not
 * enough, clears every soft reference to what is not strongly reachable and collects again (soft references are
 * cleared only then: "before OutOfMemoryError"); if that is not enough, the allocating thread gets OutOfMemoryError.
 *
 * <p>Our reading: frames are roots whole, so a value the program will not use again still holds its object (a real
 * compiler may let it go earlier). A cleared reference reaches its queue in the same step if the queue's lock is free,
 * else as soon as it is (the JDK's reference-handler thread would wait for the lock too); the time between clearing
 * and reaching the queue is not a step of its own.
 *
 * <p>Not here, and a run that comes to one of them ends and says so: the finalizer of an object that is collected, the
 * action of a program's Cleaner for one, and a reference that reaches its queue while a thread waits in the queue's
 * remove. The JDK's own Cleaner has no thread (see CleanerImpl.start among the models): a socket or a file that a
 * program forgets stays open, as it may in a JVM.
 */
public final class Collector {
    /** An allocation found the heap full, after everything that may be cleared was. */
    public static final class HeapFull extends RuntimeException {
        HeapFull() {
            super(null, null, false, false);
        }
    }

    private final Machine vm;
    private final List<Obj> weak = new ArrayList<>(); // weak and phantom
    private final List<Obj> soft = new ArrayList<>();
    private final List<Obj> toEnqueue = new ArrayList<>();
    private long used;
    private boolean throwing;
    public int collections;
    public int cleared;

    public Collector(Machine vm) {
        this.vm = vm;
    }

    /**
     * The largest array there is room for when the world gives the heap no size: a real JVM always has one, and a
     * program that asks for an array of two thousand million longs is told there is no room, whatever the heap.
     */
    public static final long LARGEST_ARRAY_WITHOUT_A_LIMIT = 1L << 28;

    /** Before an array is made: one that could never fit is refused here, and is not made to be measured. */
    public void roomFor(String arrayClass, int length) {
        long each = switch (arrayClass.charAt(1)) {
            case 'Z', 'B' -> 1;
            case 'C', 'S' -> 2;
            case 'I', 'F' -> 4;
            default -> 8;
        };
        long limit = vm.world.heap();
        if (16 + each * length > (limit == 0 ? LARGEST_ARRAY_WITHOUT_A_LIMIT : limit) && !throwing) {
            throw new HeapFull();
        }
    }

    public void allocated(Ref r) {
        if (r instanceof Obj o) {
            for (var k = o.klass; k != null; k = k.superKlass) {
                switch (k.name) {
                    case "java/lang/ref/WeakReference", "java/lang/ref/PhantomReference" -> weak.add(o);
                    case "java/lang/ref/SoftReference" -> soft.add(o);
                    default -> { }
                }
            }
        }
        long limit = vm.world.heap();
        if (limit == 0) {
            return;
        }
        used += size(r);
        if (used > limit && !throwing) {
            used = collect(false) + size(r);
            if (used > limit) {
                used = collect(true) + size(r);
            }
            if (used > limit) {
                used -= size(r);
                throw new HeapFull();
            }
        }
    }

    /** Runs what throws the OutOfMemoryError: its own allocation is let through. */
    public void throwing(Runnable r) {
        throwing = true;
        try {
            r.run();
        } finally {
            throwing = false;
        }
    }

    private static long size(Object o) {
        if (o instanceof Obj obj) {
            return 16 + 8L * obj.fieldCount();
        }
        Arr a = (Arr) o;
        return 16 + (long) a.length * (a.data instanceof byte[] ? 1 : a.data instanceof char[] || a.data instanceof short[] ? 2 : a.data instanceof int[] || a.data instanceof float[] ? 4 : 8);
    }

    /** Whether the object is a reference that a collection may clear at any time. */
    public boolean tracks(Obj o) {
        return weak.contains(o);
    }

    public int referentSlot() {
        return vm.klass("java/lang/ref/Reference").field("referent").slot;
    }

    /** The weak and phantom references that a collection now would clear. */
    public List<Obj> clearable() {
        boolean any = false;
        for (Obj w : weak) {
            any |= vm.getField(w, "referent") != null;
        }
        if (!any) {
            return List.of();
        }
        Set<Object> live = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        vm.markStrong(live, weak);
        List<Obj> out = new ArrayList<>();
        for (Obj w : weak) {
            Object referent = vm.getField(w, "referent");
            if (referent != null && !live.contains(referent)) {
                out.add(w);
            }
        }
        return out;
    }

    public void collect() {
        collect(false);
    }

    /** Returns the size of what is left. */
    private long collect(boolean softToo) {
        collections++;
        List<Obj> clearing = new ArrayList<>(weak);
        if (softToo) {
            clearing.addAll(soft);
        }
        Set<Object> live = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        vm.markStrong(live, clearing);
        for (Obj w : clearing) {
            Object referent = vm.getField(w, "referent");
            if (referent != null && !live.contains(referent)) {
                vm.setField(w, "referent", null);
                cleared++;
                if (live.contains(w)) {
                    toEnqueue.add(w);
                }
            }
        }
        for (Object o : vm.allocated()) {
            if (o instanceof Obj dead && !live.contains(dead) && dead.klass.hasFinalizer()) {
                throw new Unmodelled("the finalizer of an object that is collected (" + dead.klass.name + ")");
            }
        }
        weak.removeIf(w -> !live.contains(w));
        soft.removeIf(w -> !live.contains(w));
        enqueue();
        long size = 0;
        for (Object o : live) {
            size += size(o);
        }
        return size;
    }

    /** Whether a cleared reference stands for an action of a Cleaner that the program has made, not the JDK's own. */
    private boolean ofAProgramsCleaner(Obj r) {
        if (!r.klass.isSubclassOf(vm.klass("jdk/internal/ref/PhantomCleanable"))) {
            return false;
        }
        Object own = vm.getStatic("jdk/internal/ref/CleanerFactory", "commonCleaner");
        return own == null || vm.getField(r, "list") != vm.getField((Obj) vm.getField((Obj) own, "impl"), "phantomCleanableList");
    }

    /**
     * Hands cleared references to their queues, as ReferenceQueue.enqueue does it under the queue's lock: only when the
     * lock is free, so that a thread inside the queue is not walked over.
     */
    public void enqueue() {
        if (toEnqueue.isEmpty()) {
            return;
        }
        // This reaches into the JDK's ReferenceQueue, which holds its list under a lock: in JDK 21 a ReentrantLock
        // with a Condition, in a later JDK (seen in 25) the monitor of an object of its own. The rest is the same.
        Klass queues = vm.klass("java/lang/ref/ReferenceQueue");
        boolean byMonitor = queues.field("notEmpty") == null;
        Object none = vm.getStatic("java/lang/ref/ReferenceQueue", queues.field("NULL") != null ? "NULL" : "NULL_QUEUE");
        Object enqueued = vm.getStatic("java/lang/ref/ReferenceQueue", "ENQUEUED");
        for (java.util.Iterator<Obj> i = toEnqueue.iterator(); i.hasNext(); ) {
            Obj r = i.next();
            Object q = vm.getField(r, "queue");
            if (q == null || q == none || q == enqueued) {
                i.remove();
                continue;
            }
            Obj queue = (Obj) q;
            if (ofAProgramsCleaner(r)) {
                throw new Unmodelled("the action of a Cleaner for an object that is collected (" + r.klass.name + ")");
            }
            Obj lock = (Obj) vm.getField(queue, "lock");
            if (byMonitor ? vm.monitorWaitedOn(lock) : vm.getField((Obj) vm.getField(queue, "notEmpty"), "firstWaiter") != null) {
                throw new Unmodelled("a collected object's reference that wakes a thread in ReferenceQueue.remove");
            }
            if (byMonitor ? vm.monitorHeld(lock) : (Integer) vm.getField((Obj) vm.getField(lock, "sync"), "state") != 0) {
                continue;
            }
            Object head = vm.getField(queue, "head");
            vm.setField(r, "queue", enqueued);
            vm.setField(r, "next", head == null ? r : head);
            vm.setField(queue, "head", r);
            vm.setField(queue, "queueLength", (Long) vm.getField(queue, "queueLength") + 1);
            i.remove();
        }
    }

    /**
     * Which weak references there are (they are met in the heap; here only that the collector knows them), which wait
     * for their queue's lock, and how full the heap is: that counts what the program has dropped too, which is met nowhere.
     */
    public void state(nz.rd.determino.interp.Digest d) {
        d.named("collections").add(collections).named("references cleared").add(cleared).named("heap used").add(used).named("references to enqueue").add(toEnqueue.size());
        for (Obj r : toEnqueue) {
            d.value(r);
        }
        for (Obj w : weak) {
            d.addUnordered(d.apart().value(w));
        }
    }
}
