package examples.jdk;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The JDK's users of the common ForkJoinPool: parallel streams, {@code Arrays.parallel*}, {@code CompletableFuture}'s
 * async methods and {@code ConcurrentHashMap}'s bulk operations. Each label is the answer, and which threads did the
 * work ("main", "worker" for a common-pool worker), as on a JVM with 4 processors ({@link #main}).
 */
public final class ParallelWork {
    private ParallelWork() {}

    static final Set<String> WHO = java.util.Collections.synchronizedSet(new TreeSet<>());

    static void who() {
        String name = Thread.currentThread().getName();
        WHO.add(name.startsWith("ForkJoinPool.commonPool-worker-") ? "worker" : name);
    }

    static String done(String answer) {
        String out = answer + " by=" + WHO;
        WHO.clear();
        return out;
    }

    public static String pool() {
        return "processors=" + Runtime.getRuntime().availableProcessors() + " common=" + ForkJoinPool.getCommonPoolParallelism()
                + " pool=" + ForkJoinPool.commonPool().getParallelism();
    }

    public static String parallelStream() {
        List<Integer> list = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            list.add(i);
        }
        int sum = list.parallelStream().map(x -> {
            who();
            return x * 2;
        }).reduce(0, Integer::sum);
        return done("sum=" + sum + " parallel=" + list.parallelStream().isParallel());
    }

    public static String rangeParallel() {
        long sum = IntStream.range(0, 1000).parallel().filter(x -> {
            who();
            return x % 3 == 0;
        }).asLongStream().sum();
        String joined = IntStream.range(0, 20).boxed().parallel().map(String::valueOf).collect(Collectors.joining(","));
        return done("sum=" + sum + " joined=" + joined);
    }

    /** As the JSR-166 TCK's SplittableRandomTest: a sized parallel stream, and an unsized one limited first. */
    public static String randoms() {
        LongAdder counter = new LongAdder();
        new SplittableRandom(1).ints(200).parallel().forEach(x -> {
            who();
            counter.increment();
        });
        LongAdder limited = new LongAdder();
        new SplittableRandom(2).ints().limit(200).parallel().forEach(x -> limited.increment());
        return done("count=" + counter.sum() + " limited=" + limited.sum());
    }

    public static String randomsBy(String of) {
        IntStream s = of.equals("Random") ? new java.util.Random(1).ints(200) : new SplittableRandom(1).ints(200);
        return "" + s.parallel().map(x -> 1).sum();
    }

    public static String sortedParallel() {
        List<Integer> sorted = IntStream.range(0, 300).map(i -> (i * 7919) % 300).boxed().parallel().sorted((a, b) -> {
            who();
            return Integer.compare(a, b);
        }).collect(Collectors.toList());
        boolean inOrder = true;
        for (int i = 0; i < sorted.size(); i++) {
            inOrder &= sorted.get(i) == i;
        }
        return done("sorted=" + inOrder + " n=" + sorted.size());
    }

    public static String arrays() {
        Integer[] boxes = new Integer[100];
        Arrays.parallelSetAll(boxes, i -> {
            who();
            return 100 - i;
        });
        int[] ints = new int[100];
        Arrays.parallelSetAll(ints, i -> i);
        Arrays.parallelPrefix(ints, (a, b) -> {
            who();
            return a + b;
        });
        long[] longs = new long[64];
        Arrays.parallelSetAll(longs, i -> 1L);
        Arrays.parallelPrefix(longs, 8, 64, Long::sum);
        String[] words = new String[10_000];
        for (int i = 0; i < words.length; i++) {
            words[i] = Integer.toString((i * 7919) % words.length);
        }
        Arrays.parallelSort(words, (a, b) -> {
            who();
            return Integer.compare(Integer.parseInt(a), Integer.parseInt(b));
        });
        boolean sorted = true;
        for (int i = 0; i < words.length; i++) {
            sorted &= words[i].equals(Integer.toString(i));
        }
        Integer[] small = {5, 3, 1, 4, 2};
        Arrays.parallelSort(small);
        return done("first=" + boxes[0] + " prefix=" + ints[99] + " longs=" + longs[63] + " sorted=" + sorted + " small=" + Arrays.toString(small));
    }

    public static String completableFutures() throws Exception {
        String a = CompletableFuture.supplyAsync(() -> {
            who();
            return "a";
        }).thenApplyAsync(s -> {
            who();
            return s + "b";
        }).get();
        AtomicInteger runs = new AtomicInteger();
        CompletableFuture.runAsync(runs::incrementAndGet).join();
        return done("value=" + a + " runs=" + runs.get());
    }

    public static String mapBulk() {
        ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();
        for (int i = 0; i < 200; i++) {
            map.put(i, i);
        }
        LongAdder seen = new LongAdder();
        map.forEach(1, (k, v) -> {
            who();
            seen.increment();
        });
        Integer sum = map.reduceValues(1, Integer::sum);
        Integer found = map.search(1, (k, v) -> v == 150 ? k : null);
        return done("seen=" + seen.sum() + " sum=" + sum + " found=" + found);
    }

    /** Bulk operations that the JDK runs on the caller: a map under the threshold, no threshold to reach, one entry. */
    public static String mapBulkOnTheCaller() {
        ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();
        for (int i = 0; i < 200; i++) {
            map.put(i, i);
        }
        LongAdder seen = new LongAdder();
        map.forEach(201, (k, v) -> seen.increment());
        ConcurrentHashMap<Integer, Integer> one = new ConcurrentHashMap<>(java.util.Map.of(1, 1));
        return seen.sum() + " " + map.reduceValues(Long.MAX_VALUE, Integer::sum) + " " + one.search(1, (k, v) -> k);
    }

    /** One of each kind of bulk operation, on two entries. */
    public static String mapBulkBy(String kind) {
        class Mine extends ConcurrentHashMap<Integer, Integer> {}
        ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>(java.util.Map.of(1, 1, 2, 2));
        return switch (kind) {
            case "forEach" -> {
                map.forEach(2, (k, v) -> {});
                yield "done";
            }
            case "searchKeys" -> "" + map.searchKeys(1, k -> k == 2 ? k : null);
            case "reduceValuesToLong" -> "" + map.reduceValuesToLong(0, v -> v, 0, Long::sum);
            case "reduceEntries" -> "" + map.reduceEntries(1, java.util.Map.Entry::getValue, Integer::sum);
            case "forEachKey" -> {
                Mine mine = new Mine();
                mine.putAll(map);
                mine.forEachKey(1, k -> {});
                yield "done";
            }
            default -> throw new IllegalArgumentException(kind);
        };
    }

    /** A stream the JDK's code made with close actions (Stream.concat's) keeps them, and a sequential stream stays so. */
    public static String closes() {
        List<String> closed = java.util.Collections.synchronizedList(new ArrayList<>());
        java.util.stream.Stream<Integer> a = java.util.stream.Stream.of(1, 2).onClose(() -> closed.add("a"));
        java.util.stream.Stream<Integer> b = java.util.stream.Stream.of(3).onClose(() -> closed.add("b"));
        long n;
        try (java.util.stream.Stream<Integer> s = java.util.stream.Stream.concat(a, b).parallel()) {
            n = s.count();
        }
        List<Integer> order = new ArrayList<>();
        List.of(3, 1, 2).stream().map(x -> x * 10).forEach(order::add);
        return "n=" + n + " closed=" + closed + " order=" + order + " parallel=" + List.of(1).stream().isParallel();
    }

    /**
     * The stream copies' ways to an unmodifiable list, which in the JDK go through its internal access
     * (JavaUtilCollectionAccess): Stream.toList, Collectors.toUnmodifiableList/Set/Map, sequential and parallel.
     */
    public static String unmodifiable() {
        List<Integer> a = List.of(3, 1, 2).stream().map(x -> x * 2).toList();
        List<Integer> b = IntStream.range(0, 50).boxed().parallel().toList();
        List<Integer> c = java.util.stream.Stream.of(1, 2, 3).collect(Collectors.toUnmodifiableList());
        Set<Integer> d = java.util.stream.Stream.of(1, 2, 2).collect(Collectors.toUnmodifiableSet());
        java.util.Map<Integer, Integer> e = java.util.stream.Stream.of(1, 2).collect(Collectors.toUnmodifiableMap(x -> x, x -> x * x));
        List<Integer> nulls = java.util.stream.Stream.of(1, null).toList();
        String refused;
        try {
            a.add(1);
            refused = "no";
        } catch (UnsupportedOperationException x) {
            refused = "yes";
        }
        return "a=" + a + " b=" + b.size() + "," + b.get(49) + " c=" + c + " d=" + new TreeSet<>(d) + " e=" + new java.util.TreeMap<>(e)
                + " nulls=" + nulls + " refused=" + refused;
    }

    public static void main(String[] args) throws Exception {
        System.out.println(unmodifiable());
        System.out.println(closes());
        System.out.println(pool());
        System.out.println(parallelStream());
        System.out.println(rangeParallel());
        System.out.println(randoms());
        System.out.println(sortedParallel());
        System.out.println(arrays());
        System.out.println(completableFutures());
        System.out.println(mapBulk());
    }

    /** Sorts twice, so that nothing the first use sets up lies between the second array's store and its sort. */
    public static String sortedAfterAStore() {
        Integer[] first = {3, 1, 2}, second = {3, 1, 2};
        Arrays.parallelSort(first);
        Integer three = first[2];
        second[1] = three;
        Arrays.parallelSort(second);
        return "" + second[0] + second[1] + second[2];
    }

    public static String setsAll() {
        int[] a = new int[2];
        Arrays.parallelSetAll(a, i -> i + 1);
        return a[0] + " " + a[1];
    }

    public static String prefixes() {
        int[] a = new int[17];
        Arrays.fill(a, 1);
        Arrays.parallelPrefix(a, (x, y) -> x + y);
        return "" + a[16];
    }

    public static String sortsMany() {
        Integer[] a = new Integer[8193];
        Arrays.fill(a, 1);
        Arrays.parallelSort(a, (x, y) -> y - x);
        return "" + a[0];
    }

    /** As much as the JDK does on the calling thread, and a sort of ints, which runs none of the program's code. */
    public static String fewEnough() {
        int[] one = new int[1], some = new int[40], many = new int[8193];
        Arrays.parallelSetAll(one, i -> i + 1);
        Arrays.fill(some, 1);
        Arrays.parallelPrefix(some, 1, 17, (x, y) -> x + y);
        Integer[] boxes = {2, 3, 1};
        Arrays.parallelSort(boxes, (x, y) -> y - x);
        many[8192] = -1;
        Arrays.parallelSort(many);
        return one[0] + " " + some[16] + " " + some[17] + " " + boxes[0] + " " + many[0];
    }
}
