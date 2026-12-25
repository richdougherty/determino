package nz.rd.determino.internal.sandbox;

import java.util.Map;
import java.util.Set;

/**
 * What the JDK's own code, which nobody sees run, does with the objects it is given, by the method's name: one table, for the
 * rewriter, which asks at a call ({@link JdkCalls#sharedGiven}), and for the run, which knows the object ({@link JdkCallsRt}).
 */
final class JdkMethods {
    /** What a method reads of an object given to it. */
    enum Reads {
        /** The elements of a collection. */
        ELEMENTS,
        /** Its text, or that of each element of an array. */
        TEXT,
        /** Its hash, or that of each element of an array: what a collection holds, and nothing of another object. */
        HASH,
        /** Its equality with another object given: of two that are compared by what they hold, that. */
        EQUALITY
    }

    /** A constructor's name in a site: which class's says whether it goes through a collection ({@link #COPIES}). */
    static final String NEW = "new";

    /** The name of a string concatenation's site. */
    private static final String CONCAT = "+";

    private static final Map<String, Reads> READS = Map.ofEntries(
            Map.entry("addAll", Reads.ELEMENTS),
            Map.entry("binarySearch", Reads.ELEMENTS),
            Map.entry("containsAll", Reads.ELEMENTS),
            Map.entry("copy", Reads.ELEMENTS),
            Map.entry("copyOf", Reads.ELEMENTS),
            Map.entry("disjoint", Reads.ELEMENTS),
            Map.entry("enumeration", Reads.ELEMENTS),
            Map.entry("frequency", Reads.ELEMENTS),
            Map.entry("indexOfSubList", Reads.ELEMENTS),
            Map.entry("lastIndexOfSubList", Reads.ELEMENTS),
            Map.entry("list", Reads.ELEMENTS),
            Map.entry("max", Reads.ELEMENTS),
            Map.entry("min", Reads.ELEMENTS),
            Map.entry("putAll", Reads.ELEMENTS),
            Map.entry("removeAll", Reads.ELEMENTS),
            Map.entry("retainAll", Reads.ELEMENTS),
            Map.entry(CONCAT, Reads.TEXT),
            Map.entry("append", Reads.TEXT),
            Map.entry("contentEquals", Reads.TEXT),
            Map.entry("format", Reads.TEXT),
            Map.entry("formatted", Reads.TEXT),
            Map.entry("insert", Reads.TEXT),
            Map.entry("join", Reads.TEXT),
            Map.entry("print", Reads.TEXT),
            Map.entry("printf", Reads.TEXT),
            Map.entry("println", Reads.TEXT),
            Map.entry("toString", Reads.TEXT),
            Map.entry("valueOf", Reads.TEXT),
            Map.entry("hash", Reads.HASH),
            Map.entry("hashCode", Reads.HASH),
            Map.entry("deepEquals", Reads.EQUALITY),
            Map.entry("deepHashCode", Reads.HASH),
            Map.entry("equals", Reads.EQUALITY));

    /** The static methods of {@code Collections} that change what they are given: their first argument. */
    private static final Set<String> CHANGES =
            Set.of("addAll", "copy", "fill", "replaceAll", "reverse", "rotate", "shuffle", "sort", "swap");

    /** The classes whose constructor goes through the collection or map it is given. */
    private static final Set<String> COPIES = Set.of(
            "java.util.ArrayDeque",
            "java.util.ArrayList",
            "java.util.HashMap",
            "java.util.HashSet",
            "java.util.Hashtable",
            "java.util.IdentityHashMap",
            "java.util.LinkedHashMap",
            "java.util.LinkedHashSet",
            "java.util.LinkedList",
            "java.util.PriorityQueue",
            "java.util.TreeMap",
            "java.util.TreeSet",
            "java.util.Vector",
            "java.util.WeakHashMap",
            "java.util.concurrent.ArrayBlockingQueue",
            "java.util.concurrent.ConcurrentHashMap",
            "java.util.concurrent.ConcurrentLinkedDeque",
            "java.util.concurrent.ConcurrentLinkedQueue",
            "java.util.concurrent.ConcurrentSkipListMap",
            "java.util.concurrent.ConcurrentSkipListSet",
            "java.util.concurrent.CopyOnWriteArrayList",
            "java.util.concurrent.CopyOnWriteArraySet",
            "java.util.concurrent.LinkedBlockingDeque",
            "java.util.concurrent.LinkedBlockingQueue",
            "java.util.concurrent.LinkedTransferQueue",
            "java.util.concurrent.PriorityBlockingQueue");

    private JdkMethods() {}

    /** Whether a method of a JDK class (internal name) may read an object it is given: a constructor's name is {@code <init>}. */
    static boolean mayRead(String owner, String name) {
        return owner.startsWith("java/")
                && (name.equals("<init>") || READS.containsKey(name))
                && !(owner.equals("java/util/Arrays") && name.equals("copyOf")); // Of the array, the references alone.
    }

    /** Whether a method of a JDK class (internal name) changes the first object it is given. */
    static boolean changesFirst(String owner, String name) {
        return owner.equals("java/util/Collections") && CHANGES.contains(name);
    }

    /** What the call of a site, by its class (binary name) and method, reads of a collection it is given; null if nothing known. */
    static Reads reads(String owner, String name) {
        return name.equals(NEW) ? COPIES.contains(owner) ? Reads.ELEMENTS : null : READS.get(name);
    }
}
