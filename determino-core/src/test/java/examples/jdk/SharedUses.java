package examples.jdk;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ways to use an object that isn't thread-safe while another thread changes it, one a row: every one is a race, whatever the
 * way. A row gives what the use saw.
 */
public class SharedUses {
    /** How a thing is made, changed by one thread, and used by the other. */
    private record Row(Supplier<Object> make, Consumer<Object> change, Function<Object, Object> use) {}

    private static final Map<String, Row> ROWS = new LinkedHashMap<>();

    @SuppressWarnings("unchecked")
    private static <T> void row(String name, Supplier<T> make, Consumer<T> change, Function<T, Object> use) {
        ROWS.put(name, new Row((Supplier<Object>) make, (Consumer<Object>) change, (Function<Object, Object>) use));
    }

    private static List<Integer> list() {
        return new ArrayList<>(List.of(1, 2));
    }

    private static Map<Integer, Integer> map() {
        return new HashMap<>(Map.of(1, 1));
    }

    private static void list(String use, Function<List<Integer>, Object> f) {
        row("ArrayList " + use, SharedUses::list, l -> l.add(3), f);
    }

    private static void map(String use, Function<Map<Integer, Integer>, Object> f) {
        row("HashMap " + use, SharedUses::map, m -> m.put(2, 3), f);
    }

    private static void collection(String kind, Supplier<Collection<Integer>> make) {
        row(kind + " size", make, c -> c.add(3), Collection::size);
        row(kind + " toString", make, c -> c.add(3), Object::toString);
        row(kind + " iterate", make, c -> c.add(3), c -> {
            int n = 0;
            for (int i : c) {
                n += i;
            }
            return n;
        });
    }

    private static void maps(String kind, Supplier<Map<Integer, Integer>> make) {
        row(kind + " get", make, m -> m.put(2, 2), m -> m.get(2));
        row(kind + " toString", make, m -> m.put(2, 2), Object::toString);
    }

    static {
        list("size", List::size);
        list("get", l -> l.get(l.size() - 1));
        list("contains", l -> l.contains(3));
        list("indexOf", l -> l.indexOf(3));
        list("containsAll", l -> l.containsAll(List.of(3)));
        list("toArray", l -> l.toArray().length);
        list("hashCode", List::hashCode);
        list("equals", l -> l.equals(List.of(1, 2)));
        list("equals, as the argument", l -> List.of(1, 2).equals(l));
        list("toString", List::toString);
        list("String.valueOf", String::valueOf);
        list("+", l -> "" + l);
        list("String.format", l -> String.format("%s", l));
        list("StringBuilder.append", l -> new StringBuilder().append(l).toString());
        list("Objects.hash", l -> Objects.hash(l));
        list("Objects.equals", l -> Objects.equals(l, List.of(1, 2)));
        list("Arrays.hashCode", l -> Arrays.hashCode(new Object[] {l}));
        list("in a list's hashCode", l -> List.of(l).hashCode());
        list("in a list's toString", l -> List.of(l).toString());
        list("in a map's equals", l -> Map.of(1, l).equals(Map.of(1, List.of(1, 2))));
        list("new ArrayList", l -> new ArrayList<>(l).size());
        list("List.copyOf", l -> List.copyOf(l).size());
        list("addAll to another", l -> {
            List<Integer> to = new LinkedList<>();
            to.addAll(l);
            return to.size();
        });
        list("iterate", l -> {
            int n = 0;
            for (int i : l) {
                n += i;
            }
            return n;
        });
        list("forEach", l -> {
            int[] n = {0};
            l.forEach(i -> n[0] += i);
            return n[0];
        });
        list("stream", l -> l.stream().mapToInt(i -> i).sum());
        list("subList", l -> l.subList(0, 1).size());
        list("unmodifiableList", l -> Collections.unmodifiableList(l).size());
        list("Collections.max", Collections::max);
        list("Collections.frequency", l -> Collections.frequency(l, 3));
        list("Collections.min", l -> Collections.min(l, Collections.reverseOrder()));
        list("Collections.disjoint", l -> Collections.disjoint(l, List.of(3)));
        list("Collections.binarySearch", l -> Collections.binarySearch(l, 3));
        list("Collections.enumeration", l -> Collections.list(Collections.enumeration(l)).size());
        list("Collections.indexOfSubList", l -> Collections.indexOfSubList(l, List.of(3)));
        list("Collections.indexOfSubList, as the second", l -> Collections.indexOfSubList(List.of(1, 2), l));
        list("Collections.lastIndexOfSubList", l -> Collections.lastIndexOfSubList(l, List.of(3)));
        list("Objects.deepEquals", l -> Objects.deepEquals(l, List.of(1, 2)));
        list("Arrays.deepEquals", l -> Arrays.deepEquals(new Object[] {l}, new Object[] {List.of(1, 2)}));
        list("Arrays.equals", l -> Arrays.equals(new Object[] {l}, new Object[] {List.of(1, 2)}));
        list("Arrays.toString", l -> Arrays.toString(new Object[] {l}));
        list("Arrays.deepToString", l -> Arrays.deepToString(new Object[] {l}));
        list("Arrays.deepHashCode", l -> Arrays.deepHashCode(new Object[] {l}));
        list("Collections.nCopies' toString", l -> Collections.nCopies(1, l).toString());
        list("new PriorityQueue", l -> new PriorityQueue<>(l).size());
        list("new LinkedBlockingQueue", l -> new java.util.concurrent.LinkedBlockingQueue<>(l).size());
        list("new CopyOnWriteArraySet", l -> new java.util.concurrent.CopyOnWriteArraySet<>(l).size());
        map("new ConcurrentSkipListMap", m -> new java.util.concurrent.ConcurrentSkipListMap<>(m).size());
        map("new IdentityHashMap", m -> new IdentityHashMap<>(m).size());
        list("Set.copyOf", l -> Set.copyOf(l).size());
        list("String.join", l -> String.join(",", (Iterable<String>) (Iterable<?>) l.stream().map(String::valueOf).toList()));
        list("removeAll of another", l -> {
            List<Integer> from = new ArrayList<>(List.of(3));
            from.removeAll(l);
            return from.size();
        });
        list("Collections.reverse", l -> {
            Collections.reverse(l);
            return l.toString();
        });
        list("Collections.swap", l -> {
            Collections.swap(l, 0, l.size() - 1);
            return l.toString();
        });
        list("sort", l -> {
            l.sort(null);
            return l.size();
        });

        map("get", m -> m.get(2));
        map("getOrDefault", m -> m.getOrDefault(2, 0));
        map("containsKey", m -> m.containsKey(2));
        map("containsValue", m -> m.containsValue(3));
        map("size", Map::size);
        map("hashCode", Map::hashCode);
        map("equals", m -> m.equals(Map.of(1, 1)));
        map("toString", Map::toString);
        map("keySet", m -> m.keySet().contains(2));
        map("values", m -> m.values().size());
        map("iterate", m -> {
            int n = 0;
            for (Map.Entry<Integer, Integer> e : m.entrySet()) {
                n += e.getValue();
            }
            return n;
        });
        map("forEach", m -> {
            int[] n = {0};
            m.forEach((k, v) -> n[0] += v);
            return n[0];
        });
        map("new HashMap", m -> new HashMap<>(m).size());
        map("Map.copyOf", m -> Map.copyOf(m).size());
        map("putAll to another", m -> {
            Map<Integer, Integer> to = new TreeMap<>();
            to.putAll(m);
            return to.size();
        });

        collection("HashSet", () -> new HashSet<>(Set.of(1)));
        collection("LinkedHashSet", () -> new LinkedHashSet<>(Set.of(1)));
        collection("TreeSet", () -> new TreeSet<>(Set.of(1)));
        collection("LinkedList", () -> new LinkedList<>(List.of(1)));
        collection("ArrayDeque", () -> new ArrayDeque<>(List.of(1)));
        collection("PriorityQueue", () -> new PriorityQueue<>(List.of(1)));
        maps("TreeMap", () -> new TreeMap<>(Map.of(1, 1)));
        maps("LinkedHashMap", () -> new LinkedHashMap<>(Map.of(1, 1)));
        maps("IdentityHashMap", () -> new IdentityHashMap<>(Map.of(1, 1)));
        maps("WeakHashMap", () -> new WeakHashMap<>(Map.of(1, 1)));

        SharedUses.<Map<Integer, Integer>>row("LinkedHashMap in access order, two gets", () -> {
            Map<Integer, Integer> m = new LinkedHashMap<>(8, 0.75f, true);
            m.put(1, 1);
            m.put(2, 2);
            return m;
        }, m -> m.get(1), m -> m.get(2) + " " + m.keySet().iterator().next());
        SharedUses.<BitSet>row("BitSet get", BitSet::new, b -> b.set(3), b -> b.get(3));
        SharedUses.<Iterator<Integer>>row("Iterator next, both", () -> list().iterator(), Iterator::next, Iterator::next);
        SharedUses.<StringJoiner>row("StringJoiner toString", () -> new StringJoiner(","), j -> j.add("a"), StringJoiner::toString);
        SharedUses.<StringBuilder>row("StringBuilder toString", StringBuilder::new, b -> b.append("a"), StringBuilder::toString);
        SharedUses.<Matcher>row("Matcher find, both", () -> Pattern.compile("a").matcher("a"), Matcher::find, Matcher::find);
    }

    public static List<String> names() {
        return List.copyOf(ROWS.keySet());
    }

    /** One thread changes the row's thing while the first thread uses it. */
    public static String run(String name) throws InterruptedException {
        Row row = ROWS.get(name);
        Object shared = row.make.get();
        Thread t = new Thread(() -> row.change.accept(shared));
        t.start();
        Object saw = row.use.apply(shared);
        t.join();
        return String.valueOf(saw);
    }
}
