import java.lang.ref.*;
import java.util.*;

/** The references of Android's library: which a collection clears, in what order finalizers run, and who tells the program. */
public class CollectsRings {
    static ReferenceQueue<Object> queue = new ReferenceQueue<>();
    static List<Object> kept = Collections.synchronizedList(new ArrayList<>());
    static StringBuffer log = new StringBuffer();
    static Object saved;

    static class Thing { final String name; Thing(String n) { name = n; } public String toString() { return name; } }
    static class Ends extends Thing {
        WeakReference<Object> weak; SoftReference<Object> soft; PhantomReference<Object> phantom; Object other;
        Ends(String n) { super(n); }
        @Override protected void finalize() {
            log.append(name + " ends, weak " + (weak == null ? "none" : weak.get()) + ", soft " + (soft == null ? "none" : soft.get()) + ", other " + other + "; ");
        }
    }
    static class Saves extends Thing {
        Saves(String n) { super(n); }
        @Override protected void finalize() { saved = this; }
    }
    static class Throws extends Thing {
        Throws(String n) { super(n); }
        @Override protected void finalize() { log.append("throws; "); throw new IllegalStateException(name); }
    }
    static class Named extends WeakReference<Object> {
        String name; Named(Object o, String n) { super(o, queue); name = n; }
    }
    static class NamedP extends PhantomReference<Object> {
        String name; NamedP(Object o, String n) { super(o, queue); name = n; }
    }
    static class NamedS extends SoftReference<Object> {
        String name; NamedS(Object o, String n) { super(o, queue); name = n; }
    }
    static String name(Reference<?> r) { return r instanceof Named n ? n.name : r instanceof NamedP n ? n.name : r instanceof NamedS n ? n.name : "" + r; }

    static void away() { System.gc(); System.runFinalization(); }
    static void told(String what) throws Exception {
        TreeSet<String> all = new TreeSet<>();
        for (Reference<?> r; (r = queue.remove(50)) != null; ) all.add(name(r) + "=" + (r instanceof NamedP ? "" : r.get()));
        System.out.println(what + ": queued " + all + ", " + log);
        log.setLength(0);
    }

    static void one() {
        Ends e = new Ends("e");
        Object only = new Thing("only");
        e.weak = new Named(only, "late weak");
        e.soft = new NamedS(new Thing("softly"), "late soft");
        e.phantom = new NamedP(new Thing("x"), "late phantom");
        kept.add(new Named(only, "early weak"));
        kept.add(new NamedP(only, "early phantom"));
        kept.add(new Named(e, "weak of e"));
        kept.add(new NamedP(e, "phantom of e"));
    }
    static void two() {
        Ends a = new Ends("a"), b = new Ends("b");
        a.other = b; b.other = "nothing";
        kept.add(new Named(b, "weak of b"));
        Saves s = new Saves("s");
        kept.add(new Named(s, "weak of s"));
        kept.add(new NamedP(s, "phantom of s"));
        new Throws("t");
    }
    static void three() { kept.add(new NamedS(new Thing("soft"), "soft")); kept.add(new NamedS(new byte[1000], "soft array")); }

    public static void main(String[] args) throws Exception {
        one(); away(); told("one"); away(); told("one again");
        two(); away(); told("two"); System.out.println("saved " + saved);
        away(); told("saved still"); saved = null; away(); told("let go");
        three(); away(); told("soft stays");
        List<byte[]> all = new ArrayList<>();
        int mb = 0;
        try { while (true) { all.add(new byte[1 << 20]); mb++; } } catch (OutOfMemoryError e) { all = null; System.out.println("full " + (mb > 200 && mb < 256)); System.out.println(e.getMessage().replaceAll("[0-9]+", "N")); }
        told("soft goes");

        WeakHashMap<Object, String> map = new WeakHashMap<>();
        Object key = new Thing("key");
        map.put(key, "stays"); map.put(new Thing("other"), "goes");
        away(); Thread.sleep(20);
        System.out.println("map " + map); Reference.reachabilityFence(key);
        ReferenceQueue<Object> q2 = new ReferenceQueue<>();
        WeakReference<Object> by = new WeakReference<>(new Object(), q2);
        System.out.println("by hand " + by.enqueue() + " " + by.enqueue() + " " + by.isEnqueued() + " " + (q2.poll() == by) + " " + by.isEnqueued() + " " + (by.get() != null));
        WeakReference<Object> r = new WeakReference<>(new Object(), q2);
        System.gc();
        System.out.println("refers " + r.refersTo(null) + " " + (q2.remove(1000) == r));
        Set<Thread> all2 = Thread.getAllStackTraces().keySet();
        for (String n : new String[] {"ReferenceQueueDaemon", "FinalizerDaemon", "FinalizerWatchdogDaemon", "HeapTaskDaemon"})
            for (Thread t : all2) if (t.getName().equals(n)) System.out.println(n + " " + t.isDaemon() + " " + t.getPriority() + " " + t.getThreadGroup().getName() + (n.startsWith("Heap") ? " " + t.getStackTrace().length : ""));
    }
}
