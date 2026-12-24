package examples;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.Vector;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * One thread changes something twice, and another reads it twice, back to back, with nothing between that is a step. Where the
 * reads differ in no outcome, a read isn't a step.
 */
public final class ReadTwice {
    private ReadTwice() {}

    private record Case<T>(Supplier<T> shared, java.util.function.Consumer<T> change, Function<T, Object> read) {}

    private record Holder(Object o) {}

    private static final Map<String, Case<?>> CASES = new LinkedHashMap<>();

    public static List<String> names() {
        return List.copyOf(CASES.keySet());
    }

    private static <C extends Collection<Integer>> void of(String name, Supplier<C> made, Function<C, Object> read) {
        CASES.put(name, new Case<C>(made, c -> {
            c.add(1);
            c.add(2);
        }, read));
    }

    private static void map(String name, Function<Map<Integer, Integer>, Object> read) {
        CASES.put(name, new Case<Map<Integer, Integer>>(ConcurrentHashMap::new, m -> {
            m.put(1, 1);
            m.put(2, 2);
        }, read));
    }

    private static void atomic(String name, Function<AtomicInteger, Object> read) {
        CASES.put(name, new Case<>(AtomicInteger::new, a -> {
            a.incrementAndGet();
            a.incrementAndGet();
        }, read));
    }

    static {
        of("size", ConcurrentLinkedQueue::new, q -> q.size());
        of("loop", ConcurrentLinkedQueue::new, q -> {
            int n = 0;
            for (Integer i : q) {
                n += i;
            }
            return n;
        });
        of("stream", ConcurrentLinkedQueue::new, q -> q.stream().map(i -> i + 1).toList());
        of("streamOfThem", ConcurrentLinkedQueue::new, q -> Stream.of(q).flatMap(Collection::stream).count());
        of("streamsJoined", ConcurrentLinkedQueue::new, q -> Stream.concat(q.stream(), Stream.of(9)).count());
        of("toArray", ConcurrentLinkedQueue::new, q -> q.toArray().length);
        of("copied", ConcurrentLinkedQueue::new, q -> new ArrayList<>(q));
        of("copiedToASet", ConcurrentLinkedQueue::new, q -> new TreeSet<>(q));
        of("copiedToADeque", ConcurrentLinkedQueue::new, q -> new ArrayDeque<>(q).size());
        of("listCopyOf", ConcurrentLinkedQueue::new, q -> List.copyOf(q));
        of("addedAll", ConcurrentLinkedQueue::new, q -> {
            List<Integer> l = new ArrayList<>();
            l.addAll(0, q);
            return l;
        });
        of("text", CopyOnWriteArrayList::new, q -> "" + q);
        of("textInAJoiner", ConcurrentLinkedQueue::new, q -> new StringJoiner(",").add(q.toString()));
        of("equalToAList", CopyOnWriteArrayList::new, q -> List.of(1).equals(q));
        of("unmodifiable", ConcurrentLinkedQueue::new, q -> Collections.unmodifiableCollection(q).size());
        of("unmodifiableText", CopyOnWriteArrayList::new, q -> Collections.unmodifiableList(q).toString());
        of("checked", () -> Collections.checkedCollection(new ConcurrentLinkedQueue<>(), Integer.class), q -> q.size());
        of("setFromMap", () -> Collections.newSetFromMap(new ConcurrentHashMap<>()), q -> q.size());
        of("lifo", () -> Collections.asLifoQueue(new ConcurrentLinkedDeque<>()), q -> q.size());
        of("skipListsHead", ConcurrentSkipListSet::new, q -> q.headSet(9).size());
        of("vector", Vector::new, q -> Collections.list(q.elements()));
        of("synchronizedList", () -> Collections.synchronizedList(new ArrayList<>()), q -> new ArrayList<>(q));
        of("synchronizedListsText", () -> Collections.synchronizedList(new ArrayList<>()), q -> "" + q);
        map("mapSize", m -> m.size());
        map("mapKeys", m -> new ArrayList<>(m.keySet()));
        map("mapEntries", m -> m.entrySet().stream().mapToInt(Map.Entry::getValue).sum());
        map("mapCopied", m -> new TreeMap<>(m));
        map("mapGetOrDefault", m -> m.getOrDefault(1, 0) + m.getOrDefault(2, 0));
        map("mapUnmodifiable", m -> Collections.unmodifiableMap(m).get(1));
        atomic("atomic", a -> a.get());
        atomic("atomicsText", a -> "" + a);
        atomic("atomicAsANumber", a -> ((Number) a).intValue());
        atomic("atomicAppended", a -> new StringBuilder().append(a).toString());
        atomic("atomicsTextOfObjects", a -> Objects.toString(a));
        atomic("streamOfAtomicsJoined", a -> Stream.of(a).map(String::valueOf).collect(Collectors.joining()));
        CASES.put("adder", new Case<>(LongAdder::new, a -> {
            a.increment();
            a.increment();
        }, a -> a.sum()));
        CASES.put("reference", new Case<>(() -> new AtomicReference<>(0), r -> {
            r.set(1);
            r.set(2);
        }, r -> "" + r));
        CASES.put("stringBuffer", new Case<>(StringBuffer::new, b -> {
            b.append(1);
            b.append(2);
        }, b -> ((CharSequence) b).length()));
        CASES.put("properties", new Case<>(Properties::new, p -> {
            p.setProperty("1", "1");
            p.setProperty("2", "2");
        }, p -> p.stringPropertyNames().size()));

        // What holds the atomic is the JDK's, and shares nothing itself.
        atomic("listOfAnAtomicsText", a -> List.of(a).toString());
        atomic("mapOfAnAtomicsText", a -> Map.of("a", a).toString());
        atomic("optionalAtomicsText", a -> Optional.of(a).toString());
        atomic("recordOfAnAtomicsText", a -> new Holder(a).toString());
    }

    public static void run(String name) {
        Case<?> c = CASES.get(name);
        twice(c);
    }

    private static <T> void twice(Case<T> c) {
        T shared = c.shared.get();
        Function<T, Object> read = c.read;
        new Thread(() -> c.change.accept(shared)).start();
        new Thread(() -> {
            Object first = read.apply(shared);
            Object second = read.apply(shared);
            System.out.println(String.valueOf(first).equals(String.valueOf(second)) ? "same" : "different");
        }).start();
    }
}
