package examples;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Iteration orders of hash collections keyed by objects that hash by identity: they follow the
 * identity hashes, so they must be the same in every run of a seed.
 */
public final class HashOrders {
    private HashOrders() {}

    public static String threads() {
        Set<Thread> set = new HashSet<>();
        for (int i = 0; i < 8; i++) {
            set.add(new Thread("t" + i));
        }
        StringBuilder sb = new StringBuilder();
        for (Thread t : set) {
            sb.append(t.getName()).append(' ');
        }
        return sb.toString().trim();
    }

    public static String arrays() {
        Map<int[], Integer> map = new HashMap<>();
        for (int i = 0; i < 8; i++) {
            map.put(new int[] {i}, i);
        }
        List<Integer> order = new ArrayList<>(map.values());
        return order.toString();
    }

    public static String atomics() {
        Map<AtomicInteger, Integer> map = new ConcurrentHashMap<>();
        for (int i = 0; i < 8; i++) {
            map.put(new AtomicInteger(i), i);
        }
        return new ArrayList<>(map.values()).toString();
    }

    public static String classes() throws Exception {
        Set<Class<?>> set = new HashSet<>();
        for (Class<?> c : new Class<?>[] {HashOrders.class, Inner1.class, Inner2.class, Inner3.class, Inner4.class, Inner5.class}) {
            set.add(c);
        }
        StringBuilder sb = new StringBuilder();
        for (Class<?> c : set) {
            sb.append(c.getSimpleName()).append(' ');
        }
        return sb.toString().trim();
    }

    static class Inner1 {}
    static class Inner2 {}
    static class Inner3 {}
    static class Inner4 {}
    static class Inner5 {}

    /** {@code Set.of} and {@code Map.of} iterate in a salted order: fixed by the seed in the sandbox. */
    public static String immutables() {
        Set<String> set = Set.of("a", "b", "c", "d", "e", "f", "g", "h");
        Map<String, Integer> map = Map.of("a", 1, "b", 2, "c", 3, "d", 4);
        boolean rejects;
        try {
            Set.of("x", "x");
            rejects = false;
        } catch (IllegalArgumentException e) {
            rejects = true;
        }
        return String.join("", set) + " " + map.keySet() + " " + Set.copyOf(java.util.List.of("q", "q")).size() + " " + rejects
                + " " + map.get("c");
    }

    /**
     * A {@code Set.of} built by the JDK's own code, not the guest's: {@code Charset.aliases()}.
     * Its order is salted per host process (Tomcat's CharsetCache fills a map from it, and a
     * different order there moved a preemption point), so the sandbox swaps it for its own: the
     * class, whether two calls give the same set, the order.
     */
    public static String hostImmutables() {
        java.nio.charset.Charset latin1 = java.nio.charset.Charset.forName("ISO-8859-1");
        Set<String> aliases = latin1.aliases();
        return aliases.getClass().getName() + " " + (aliases == latin1.aliases()) + " " + String.join(",", aliases);
    }

    /** Collectors that build hash sets and maps: of threads, which hash by identity. */
    public static String collectors() {
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            threads.add(new Thread("t" + i));
        }
        StringBuilder sb = new StringBuilder();
        for (Thread t : threads.stream().collect(java.util.stream.Collectors.toSet())) {
            sb.append(t.getName());
        }
        sb.append(' ');
        threads.stream().collect(java.util.stream.Collectors.toMap(t -> t, Thread::getName)).values().forEach(sb::append);
        sb.append(' ');
        threads.stream().collect(java.util.stream.Collectors.groupingBy(t -> (Object) t)).values().forEach(l -> sb.append(l.get(0).getName()));
        sb.append(' ');
        threads.stream().collect(java.util.stream.Collectors.toUnmodifiableSet()).forEach(t -> sb.append(t.getName()));
        return sb.toString();
    }

    static final class Item {
        final String name;

        Item(String name) {
            this.name = name;
        }
    }

    /** A HashSet of the program's own objects, which hash by identity: the order is the hashes'. */
    public static String objects() {
        Set<Item> items = new HashSet<>();
        for (String n : new String[] {"a", "b", "c", "d", "e", "f"}) {
            items.add(new Item(n));
        }
        StringBuilder sb = new StringBuilder();
        for (Item i : items) {
            sb.append(i.name);
        }
        return sb.toString();
    }

    /** What identifies its keys by the object alone: made here, of a JDK class, and the JVM's own (a constant, a class). */
    public static String identities() {
        Map<Object, String> map = new IdentityHashMap<>();
        for (int i = 0; i < 6; i++) {
            map.put(new Object(), "o" + i);
            map.put(new AtomicInteger(i), "a" + i);
            map.put(i, "i" + i);
        }
        for (Object k : new Object[] {"x", "y", HashOrders.class, Inner1.class, String.class, Thread.State.NEW}) {
            map.put(k, k.toString());
        }
        return String.join(" ", map.values());
    }

    private static final class SameHash {
        @Override
        public int hashCode() {
            return 1;
        }
    }

    /** Keys of one hash that can't be compared: a HashMap's tree orders them by their identity hashes. */
    public static String collisions() {
        Map<Object, Integer> map = new HashMap<>(256);
        List<Object> keys = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            keys.add(new SameHash());
            map.put(keys.get(i), i);
        }
        for (int i = 0; i < 40; i += 3) {
            map.remove(keys.get(i));
        }
        return map.values().toString();
    }
}
