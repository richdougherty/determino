package examples.memory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Two threads, met once already, that then meet only in an object that a collection, a record or an {@code Optional}
 * holds: one changes it, the other has the JDK's code make the holder's text, hash or equality.
 */
public class Holds {
    private static final Object LOCK = new Object();
    private static int turns;

    private static int turn() {
        synchronized (LOCK) {
            return ++turns;
        }
    }

    private static String two(Runnable change, Callable<?> read) throws InterruptedException {
        Object[] seen = new Object[2];
        Thread a = new Thread(() -> {
            turn();
            seen[0] = turn();
            change.run();
        });
        Thread b = new Thread(() -> {
            seen[1] = turn();
            try {
                seen[1] += " " + read.call();
            } catch (Exception e) {
                seen[1] += " " + e;
            }
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return seen[0] + ", " + seen[1];
    }

    private record Pair(int id, Object value) {}

    public static String list() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        List<AtomicInteger> l = List.of(n);
        return two(n::incrementAndGet, () -> "" + l);
    }

    public static String listsOwn() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        List<AtomicInteger> l = List.of(n);
        return two(n::incrementAndGet, () -> l.toString());
    }

    public static String arrayList() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        List<AtomicInteger> l = new ArrayList<>(List.of(n));
        return two(n::incrementAndGet, () -> String.valueOf(l));
    }

    public static String view() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        List<AtomicInteger> l = Collections.unmodifiableList(new ArrayList<>(List.of(n)));
        return two(n::incrementAndGet, () -> "" + l);
    }

    public static String nested() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        List<Optional<AtomicInteger>> l = List.of(Optional.of(n));
        return two(n::incrementAndGet, () -> "" + l);
    }

    public static String hashMap() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        Map<String, AtomicInteger> m = new HashMap<>(Map.of("a", n));
        return two(n::incrementAndGet, () -> "" + m);
    }

    public static String mapOf() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        Map<String, AtomicInteger> m = Map.of("a", n);
        return two(n::incrementAndGet, () -> "" + m);
    }

    public static String treeMap() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        Map<String, AtomicInteger> m = new TreeMap<>(Map.of("a", n));
        return two(n::incrementAndGet, () -> "" + m);
    }

    public static String entry() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        Map.Entry<String, AtomicInteger> e = Map.entry("a", n);
        return two(n::incrementAndGet, () -> "" + e);
    }

    public static String optional() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        Optional<AtomicInteger> o = Optional.of(n);
        return two(n::incrementAndGet, () -> "" + o);
    }

    public static String optionals() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        Optional<AtomicInteger> o = Optional.of(n);
        return two(n::incrementAndGet, o::toString);
    }

    public static String record() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        Pair p = new Pair(1, n);
        return two(n::incrementAndGet, () -> "" + p);
    }

    public static String recordsOwn() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        Pair p = new Pair(1, n);
        return two(n::incrementAndGet, p::toString);
    }

    public static String formatted() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        List<AtomicInteger> l = List.of(n);
        return two(n::incrementAndGet, () -> String.format("%s", l));
    }

    public static String array() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        AtomicInteger[] a = {n};
        return two(n::incrementAndGet, () -> Arrays.toString(a));
    }

    public static String concurrentMap() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        Map<String, AtomicInteger> m = new ConcurrentHashMap<>(Map.of("a", n));
        return two(n::incrementAndGet, () -> "" + m);
    }

    public static String linkedQueue() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        ConcurrentLinkedQueue<AtomicInteger> q = new ConcurrentLinkedQueue<>(List.of(n));
        return two(n::incrementAndGet, () -> "" + q);
    }

    public static String blockingQueue() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        LinkedBlockingQueue<AtomicInteger> q = new LinkedBlockingQueue<>(List.of(n));
        return two(n::incrementAndGet, () -> "" + q);
    }

    public static String deepArray() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        Object[] a = {new Object[] {n}};
        return two(n::incrementAndGet, () -> Arrays.deepToString(a));
    }

    /** An atomic's own hash and equality are its identity's: another thread's change is nothing to them. */
    public static String identity() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        List<AtomicInteger> l = List.of(n);
        Pair p = new Pair(1, n);
        return two(n::incrementAndGet, () -> l.equals(List.of(n)) && l.contains(n) && p.equals(new Pair(1, n)));
    }

    /** Text, hash and equality of what holds nothing that threads share: no steps of their own. */
    public static String plain() {
        List<Object> l = new ArrayList<>(List.of("a", 1, Optional.of(2L), Map.of("b", 'c')));
        Pair p = new Pair(1, l);
        Map<Object, Object> m = new HashMap<>();
        m.put(p, l);
        return p + " " + l.equals(List.copyOf(l)) + " " + m.containsKey(new Pair(1, l)) + " " + (p.hashCode() == new Pair(1, l).hashCode());
    }

    record Kinds(int i, long l, double d, float f, char c, boolean b, byte y, short s, String t, Object o, int[] a) {}

    record None() {}

    /** A record's text, as the JDK makes it. */
    public static String kinds() {
        return new Kinds(1, 2L, 3.0, 4.5f, 'c', true, (byte) 6, (short) 7, null, List.of(8), null) + " " + new None() + " "
                + new Pair(1, null).equals(new Pair(1, null)) + " " + new Pair(1, null).equals(null) + " "
                + new Pair(1, 1.0).equals(new Pair(1, 1.0f)) + " " + new Pair(2, null).hashCode();
    }

    public static String reference() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        AtomicReference<AtomicInteger> r = new AtomicReference<>(n);
        return two(n::incrementAndGet, () -> "" + r);
    }

    public static String equality() throws InterruptedException {
        CopyOnWriteArrayList<Integer> c = new CopyOnWriteArrayList<>();
        List<Object> l = List.of(c);
        return two(() -> c.add(1), () -> l.equals(List.of(List.of(1))));
    }

    public static String hash() throws InterruptedException {
        CopyOnWriteArrayList<Integer> c = new CopyOnWriteArrayList<>();
        List<Object> l = new ArrayList<>(List.of(c));
        return two(() -> c.add(1), () -> l.hashCode() == 32);
    }

    public static String optionalsHash() throws InterruptedException {
        CopyOnWriteArrayList<Integer> c = new CopyOnWriteArrayList<>();
        Optional<Object> o = Optional.of(c);
        return two(() -> c.add(1), () -> o.hashCode() == 1);
    }

    public static String recordsHash() throws InterruptedException {
        CopyOnWriteArrayList<Integer> c = new CopyOnWriteArrayList<>();
        Pair p = new Pair(0, c);
        return two(() -> c.add(1), () -> p.hashCode() == 1);
    }

    public static String recordsEquality() throws InterruptedException {
        CopyOnWriteArrayList<Integer> c = new CopyOnWriteArrayList<>();
        Pair p = new Pair(0, c), q = new Pair(0, List.of(1));
        return two(() -> c.add(1), () -> p.equals(q));
    }

    public static String contains() throws InterruptedException {
        CopyOnWriteArrayList<Integer> c = new CopyOnWriteArrayList<>();
        List<Object> l = new ArrayList<>(List.of(c));
        return two(() -> c.add(1), () -> l.contains(List.of(1)));
    }

    public static String objectsEquals() throws InterruptedException {
        CopyOnWriteArrayList<Integer> c = new CopyOnWriteArrayList<>();
        Optional<Object> o = Optional.of(c);
        return two(() -> c.add(1), () -> Objects.equals(o, Optional.of(List.of(1))));
    }

    /** Two held, changed in turn: the text may have the first as it was and the second as it is. */
    public static String between() throws InterruptedException {
        AtomicInteger m = new AtomicInteger(), n = new AtomicInteger();
        List<AtomicInteger> l = List.of(m, n);
        String[] seen = new String[1];
        Thread t = new Thread(() -> seen[0] = "" + l);
        t.start();
        m.incrementAndGet();
        n.incrementAndGet();
        t.join();
        return seen[0];
    }
}
