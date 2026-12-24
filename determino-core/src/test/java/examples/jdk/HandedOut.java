package examples.jdk;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.Supplier;

/**
 * A collection used through something it gave out before the other thread began (an iterator, a set over a part of it), or
 * inside {@code Collections.synchronizedList} and its like, while another thread adds to it.
 */
public class HandedOut {
    private static String against(Runnable change, Supplier<Object> use) throws InterruptedException {
        Thread b = new Thread(change);
        b.start();
        Object saw;
        try {
            saw = use.get();
        } catch (ConcurrentModificationException e) {
            saw = "CME";
        }
        b.join();
        return "" + saw;
    }

    private static int sum(Iterable<Integer> all) {
        int n = 0;
        for (int i : all) {
            n += i;
        }
        return n;
    }

    /** The set's iterator is one of the map it keeps its elements in. */
    public static String iterator(String kind) throws InterruptedException {
        List<Integer> of = List.of(1, 2);
        Set<Integer> s = kind.equals("HashSet") ? new HashSet<>(of) : kind.equals("TreeSet") ? new TreeSet<>(of) : new LinkedHashSet<>(of);
        Iterator<Integer> it = s.iterator();
        return against(() -> s.add(3), it::next);
    }

    public static String headSet() throws InterruptedException {
        TreeSet<Integer> s = new TreeSet<>(List.of(1, 2));
        SortedSet<Integer> h = s.headSet(5);
        return against(() -> s.add(3), h::size);
    }

    public static String descendingSet() throws InterruptedException {
        TreeSet<Integer> s = new TreeSet<>(List.of(1, 2));
        SortedSet<Integer> d = s.descendingSet();
        return against(() -> s.add(3), d::first);
    }

    public static String enumeration() throws InterruptedException {
        List<Integer> l = new ArrayList<>(List.of(1, 2));
        Enumeration<Integer> e = Collections.enumeration(l);
        return against(() -> l.add(3), e::nextElement);
    }

    /** The classic mistake: a synchronized wrapper locks for each call, and its iterator, which is the list's own, for none. */
    public static String synchronizedList() throws InterruptedException {
        List<Integer> l = Collections.synchronizedList(new ArrayList<>(List.of(1, 2)));
        return against(() -> l.add(3), () -> sum(l));
    }

    public static String synchronizedMapsKeys() throws InterruptedException {
        Map<Integer, Integer> m = Collections.synchronizedMap(new HashMap<>(Map.of(1, 2)));
        return against(() -> m.put(3, 3), () -> sum(m.keySet()));
    }

    /** As its javadoc says to. */
    public static String synchronizedListLocked() throws InterruptedException {
        List<Integer> l = Collections.synchronizedList(new ArrayList<>(List.of(1, 2)));
        return against(() -> l.add(3), () -> {
            synchronized (l) {
                return sum(l);
            }
        });
    }

    public static String synchronizedMapsKeysLocked() throws InterruptedException {
        Map<Integer, Integer> m = Collections.synchronizedMap(new HashMap<>(Map.of(1, 2)));
        return against(() -> m.keySet().remove(1), () -> {
            synchronized (m) {
                return sum(m.keySet());
            }
        });
    }

    /** forEach takes the wrapper's lock itself. */
    public static String synchronizedForEach() throws InterruptedException {
        List<Integer> l = Collections.synchronizedList(new ArrayList<>(List.of(1, 2)));
        return against(() -> l.add(3), () -> {
            int[] n = {0};
            l.forEach(i -> n[0] += i);
            return n[0];
        });
    }

    public static String synchronizedTwice() throws InterruptedException {
        Collection<Integer> c = Collections.synchronizedCollection(Collections.synchronizedSet(new HashSet<>(List.of(1, 2))));
        return against(() -> c.add(3), () -> c.contains(3));
    }

    private static volatile boolean begun;

    /** The other thread adds only once forEach has begun, and so was told of it: forEach still has the list to go through. */
    public static String forEachBegun() throws InterruptedException {
        begun = false;
        List<Integer> l = new ArrayList<>(List.of(1, 2));
        return against(
                () -> {
                    if (begun) {
                        l.add(3);
                    }
                },
                () -> {
                    int[] n = {0};
                    l.forEach(i -> {
                        n[0] += i;
                        begun = true;
                    });
                    return n[0];
                });
    }
}
