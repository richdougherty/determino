package examples.jdk;

import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** An object that the program makes while a concurrent collection's method runs, and another thread finds in the collection. */
public final class MadeInside {
    private MadeInside() {}

    private static List<String> made() {
        List<String> made = new ArrayList<>();
        made.add("x");
        made.add("y");
        return made;
    }

    /** One thread puts a list there as another looks for it: how long it is, or that there is none yet. */
    private static String found(Runnable puts, Supplier<List<String>> looks) throws InterruptedException {
        String[] found = {""};
        Thread a = new Thread(puts);
        Thread b = new Thread(() -> {
            List<String> l = looks.get();
            found[0] = l == null ? "none" : "" + l.size();
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return found[0];
    }

    public static String inAMap(String kind, String call) throws InterruptedException {
        Map<Integer, List<String>> m =
                switch (kind) {
                    case "hash" -> new ConcurrentHashMap<>();
                    case "skip list" -> new ConcurrentSkipListMap<>();
                    case "sub-map" -> new ConcurrentSkipListMap<Integer, List<String>>().headMap(9);
                    case "not thread-safe" -> new HashMap<>();
                    default -> throw new IllegalArgumentException(kind);
                };
        if (!call.equals("computeIfAbsent") && !call.equals("compute")) {
            m.put(1, new ArrayList<>());
        }
        return found(
                () -> {
                    switch (call) {
                        case "computeIfAbsent" -> m.computeIfAbsent(1, k -> made());
                        case "computeIfPresent" -> m.computeIfPresent(1, (k, v) -> made());
                        case "compute" -> m.compute(1, (k, v) -> made());
                        case "merge" -> m.merge(1, List.of(), (v, w) -> made());
                        case "replaceAll" -> m.replaceAll((k, v) -> made());
                        default -> throw new IllegalArgumentException(call);
                    }
                },
                () -> m.get(1));
    }

    public static String inAListsReplaceAll() throws InterruptedException {
        List<List<String>> lists = new CopyOnWriteArrayList<>(List.of(new ArrayList<>()));
        return found(() -> lists.replaceAll(l -> made()), () -> lists.get(0));
    }

    /** The program's own collection, which makes its elements as it is asked for them. */
    public static String asAskedFor(String call) throws InterruptedException {
        ConcurrentLinkedQueue<List<String>> queue = new ConcurrentLinkedQueue<>();
        ConcurrentHashMap<Integer, List<String>> map = new ConcurrentHashMap<>();
        List<List<String>> lists = new AbstractList<>() {
            @Override
            public List<String> get(int i) {
                return made();
            }

            @Override
            public int size() {
                return 1;
            }
        };
        return switch (call) {
            case "addAll" -> found(() -> queue.addAll(lists), queue::peek);
            case "toConcurrentMap" -> found(
                    () -> Stream.of(1).collect(Collectors.toConcurrentMap(k -> k, k -> made(), (v, w) -> v, () -> map)),
                    () -> map.get(1));
            case "putAll" -> found(
                    () -> map.putAll(new AbstractMap<>() {
                        @Override
                        public Set<Entry<Integer, List<String>>> entrySet() {
                            return Set.of(Map.entry(1, made()));
                        }
                    }),
                    () -> map.get(1));
            default -> throw new IllegalArgumentException(call);
        };
    }

    /** What is done to the list once it is in the map races with the thread that finds it there. */
    public static String addedAfter() throws InterruptedException {
        Map<Integer, List<String>> m = new ConcurrentHashMap<>();
        return found(() -> m.computeIfAbsent(1, k -> made()).add("z"), () -> m.get(1));
    }

    static final class Box {
        int v;
    }

    /** A plain field, written where the box is made. */
    public static String field() throws InterruptedException {
        Map<Integer, Box> m = new ConcurrentHashMap<>();
        String[] seen = {""};
        Thread a = new Thread(() -> m.computeIfAbsent(1, k -> {
            Box b = new Box();
            b.v = 1;
            return b;
        }));
        Thread b = new Thread(() -> {
            Box found = m.get(1);
            seen[0] = found == null ? "none" : "" + found.v;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return seen[0];
    }

    /** The function puts something else in another map first: another thread may come between the two. */
    public static String twoMaps() throws InterruptedException {
        Map<Integer, Integer> one = new ConcurrentHashMap<>();
        Map<Integer, Integer> two = new ConcurrentHashMap<>();
        Thread a = new Thread(() -> one.computeIfAbsent(1, k -> {
            two.put(1, 1);
            return 1;
        }));
        a.start();
        String seen = two.get(1) + " " + one.get(1);
        a.join();
        return seen;
    }
}
