package probe.grid;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Collections, strings and numbers in bulk: the same long sequences of calls, drawn from a fixed seed, on a real JVM and
 * on the machine. A line has a hash of the results of some fifty calls and what the thing looked like after them.
 * Not here, as the machine has no model of what they need: locale data (Scanner, a capital sigma made small, %,d in the root locale) and the
 * names of characters (inflated by a native library).
 */
public final class Bulk {
    private Bulk() {}

    private static final StringBuilder OUT = new StringBuilder();

    public static Object run(String part) throws Exception {
        OUT.setLength(0);
        switch (part) {
            case "lists" -> lists();
            case "queues" -> queues();
            case "maps" -> maps();
            case "utilities" -> utilities();
            case "streams" -> streams();
            case "strings" -> strings();
            case "builders" -> builders();
            case "patterns" -> patterns();
            case "characters" -> characters();
            case "big" -> big();
            default -> throw new IllegalArgumentException(part);
        }
        return OUT.toString();
    }

    private static String told(Callable<?> c) {
        try {
            Object o = c.call();
            return o instanceof Object[] a ? Arrays.deepToString(a) : o instanceof byte[] b ? Arrays.toString(b) : o instanceof char[] b ? Arrays.toString(b)
                    : o instanceof int[] b ? Arrays.toString(b) : String.valueOf(o);
        } catch (NullPointerException e) {
            return "java.lang.NullPointerException"; // the message in which HotSpot tells what was null is not modelled
        } catch (Exception | StackOverflowError e) {
            return e.getClass().getName() + ": " + e.getMessage();
        }
    }

    private static void line(String what, Callable<?> c) {
        OUT.append(what).append(" = ").append(told(c)).append('\n');
    }

    /** The calls so far of one thing, told now and then. */
    private static final class Calls {
        final String name;
        final StringBuilder results = new StringBuilder();
        int calls;

        Calls(String name) {
            this.name = name;
        }

        void call(Callable<?> c, Object state) {
            results.append(told(c)).append(' ');
            if (++calls % 50 == 0) {
                OUT.append(name).append(' ').append(calls).append(" = ").append(results.toString().hashCode()).append(' ').append(state).append('\n');
                results.setLength(0);
            }
        }
    }

    private static void lists() {
        Map<String, Supplier<List<Integer>>> all = new LinkedHashMap<>();
        all.put("ArrayList", ArrayList::new);
        all.put("LinkedList", LinkedList::new);
        all.put("Vector", Vector::new);
        all.put("CopyOnWriteArrayList", CopyOnWriteArrayList::new);
        all.put("checkedList", () -> Collections.checkedList(new ArrayList<>(), Integer.class));
        all.put("synchronizedList", () -> Collections.synchronizedList(new ArrayList<>()));
        all.put("subList", () -> new ArrayList<>(List.of(1, 2, 3)).subList(1, 2));
        all.forEach((name, make) -> {
            List<Integer> l = make.get();
            Random r = new Random(7);
            Calls calls = new Calls(name);
            for (int i = 0; i < 400; i++) {
                int x = r.nextInt(20), at = r.nextInt(12) - 1;
                switch (r.nextInt(22)) {
                    case 0, 1, 2, 3 -> calls.call(() -> l.add(x), l);
                    case 4, 5 -> calls.call(() -> { l.add(at, x); return null; }, l);
                    case 6 -> calls.call(() -> l.remove(at), l);
                    case 7 -> calls.call(() -> l.remove((Integer) x), l);
                    case 8 -> calls.call(() -> l.set(at, x), l);
                    case 9 -> calls.call(() -> l.get(at), l);
                    case 10 -> calls.call(() -> l.indexOf(x) + " " + l.lastIndexOf(x) + " " + l.contains(x), l);
                    case 11 -> calls.call(() -> l.addAll(at, List.of(x, x + 1)), l);
                    case 12 -> calls.call(() -> l.removeAll(List.of(x)), l);
                    case 13 -> calls.call(() -> l.removeIf(e -> e % 7 == x), l);
                    case 14 -> calls.call(() -> { l.replaceAll(e -> e + 1); return l.hashCode(); }, l);
                    case 15 -> calls.call(() -> { l.sort(at < 5 ? null : Comparator.reverseOrder()); return l.toString(); }, l);
                    case 16 -> calls.call(() -> l.subList(at, at + 3).toString(), l);
                    case 17 -> calls.call(() -> { l.subList(at, at + 2).clear(); return l.size(); }, l);
                    case 18 -> calls.call(() -> {
                        for (Integer e : l) {
                            if (e == x) {
                                l.add(99); // the iterator finds out, or doesn't look
                            }
                        }
                        return l.size();
                    }, l);
                    case 19 -> calls.call(() -> {
                        ListIterator<Integer> it = l.listIterator(at);
                        StringBuilder b = new StringBuilder();
                        while (it.hasPrevious()) {
                            int e = it.previous();
                            b.append(it.nextIndex()).append(':').append(e).append(' ');
                            if (e == x) {
                                it.set(50);
                                it.remove();
                            }
                        }
                        return b;
                    }, l);
                    case 20 -> calls.call(() -> l.getFirst() + " " + l.removeLast() + " " + l.reversed(), l);
                    default -> calls.call(() -> l.toArray(new Integer[2]).length + " " + l.equals(new ArrayList<>(l)), l);
                }
            }
        });
    }

    private static void queues() {
        Map<String, Deque<Integer>> deques = new LinkedHashMap<>();
        deques.put("ArrayDeque", new ArrayDeque<>(2));
        deques.put("LinkedList", new LinkedList<>());
        deques.put("ConcurrentLinkedDeque", new ConcurrentLinkedDeque<>());
        deques.put("LinkedBlockingDeque", new java.util.concurrent.LinkedBlockingDeque<>(9));
        deques.forEach((name, q) -> {
            Random r = new Random(3);
            Calls calls = new Calls(name);
            for (int i = 0; i < 400; i++) {
                int x = r.nextInt(20);
                switch (r.nextInt(14)) {
                    case 0, 1 -> calls.call(() -> { q.addFirst(x); return null; }, q);
                    case 2, 3 -> calls.call(() -> { q.addLast(x); return null; }, q);
                    case 4 -> calls.call(q::pollFirst, q);
                    case 5 -> calls.call(q::pollLast, q);
                    case 6 -> calls.call(q::removeFirst, q);
                    case 7 -> calls.call(() -> q.peekFirst() + " " + q.peekLast(), q);
                    case 8 -> calls.call(() -> q.removeFirstOccurrence(x) + " " + q.removeLastOccurrence(x), q);
                    case 9 -> calls.call(() -> q.offerFirst(x) + " " + q.size(), q);
                    case 10 -> calls.call(() -> q.descendingIterator().hasNext() + " " + q.contains(x), q);
                    case 11 -> calls.call(() -> q.removeIf(e -> e == x), q);
                    case 12 -> calls.call(() -> q.offer(null), q);
                    default -> calls.call(() -> {
                        for (Iterator<Integer> it = q.iterator(); it.hasNext();) {
                            if (it.next() == x) {
                                it.remove();
                            }
                        }
                        return q.pop();
                    }, q);
                }
            }
        });
        for (Queue<String> q : List.<Queue<String>>of(new PriorityQueue<>(), new PriorityQueue<>(3, Comparator.reverseOrder()), new java.util.concurrent.PriorityBlockingQueue<>())) {
            Random r = new Random(4);
            Calls calls = new Calls(q.getClass().getSimpleName());
            for (int i = 0; i < 300; i++) {
                String x = Integer.toString(r.nextInt(400), 36);
                switch (r.nextInt(6)) {
                    case 0, 1, 2 -> calls.call(() -> q.add(x), q);
                    case 3 -> calls.call(q::poll, q);
                    case 4 -> calls.call(() -> q.remove(x), q);
                    default -> calls.call(() -> q.removeIf(e -> e.startsWith(x)) + q.peek(), q);
                }
            }
        }
    }

    enum Day { MON, TUE, WED, THU, FRI, SAT, SUN }

    private static void maps() {
        Map<String, Map<String, Integer>> all = new LinkedHashMap<>();
        all.put("HashMap", new HashMap<>(1));
        all.put("LinkedHashMap by access", new LinkedHashMap<>(4, 0.5f, true));
        all.put("LinkedHashMap that forgets", new LinkedHashMap<>() {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Integer> e) {
                return size() > 9;
            }
        });
        all.put("TreeMap", new TreeMap<>());
        all.put("TreeMap by length", new TreeMap<>(Comparator.comparing(String::length).thenComparing(Comparator.reverseOrder())));
        all.put("Hashtable", new Hashtable<>());
        all.put("ConcurrentHashMap", new ConcurrentHashMap<>());
        all.put("ConcurrentSkipListMap", new ConcurrentSkipListMap<>());
        all.put("WeakHashMap", new WeakHashMap<>());
        // Strings of one hash code make long chains, which HashMap and ConcurrentHashMap turn into trees.
        String[] keys = new String[64];
        for (int i = 0; i < keys.length; i++) {
            StringBuilder b = new StringBuilder();
            for (int bit = 0; bit < 5; bit++) {
                b.append((i >> bit & 1) == 0 ? "Aa" : "BB");
            }
            keys[i] = i < 32 ? b.toString() : Integer.toString(i * 7919, 36);
        }
        all.forEach((name, m) -> {
            Random r = new Random(11);
            Calls calls = new Calls(name);
            for (int i = 0; i < 700; i++) {
                String k = r.nextInt(60) == 0 && !(m instanceof WeakHashMap) /* there a null goes by an object's identity */ ? null : keys[r.nextInt(keys.length)];
                int v = r.nextInt(9);
                switch (r.nextInt(17)) {
                    case 0, 1, 2, 3, 4 -> calls.call(() -> m.put(k, v), m);
                    case 5, 6 -> calls.call(() -> m.remove(k), m);
                    case 7 -> calls.call(() -> m.get(k) + " " + m.containsKey(k) + " " + m.getOrDefault(k, -1), m);
                    case 8 -> calls.call(() -> m.merge(k, v, (a, b) -> a + b > 9 ? null : a + b), m);
                    case 9 -> calls.call(() -> m.compute(k, (a, b) -> b == null ? v : b == 1 ? null : b - 1), m);
                    case 10 -> calls.call(() -> m.computeIfAbsent(k, a -> a.length()), m);
                    case 11 -> calls.call(() -> m.computeIfPresent(k, (a, b) -> null), m);
                    case 12 -> calls.call(() -> m.putIfAbsent(k, v) + " " + m.replace(k, v, v + 1), m);
                    case 13 -> calls.call(() -> m.entrySet().removeIf(e -> e.getValue() == v) + " " + m.size(), m);
                    case 14 -> calls.call(() -> m.values().remove(v) + " " + m.keySet().contains(k), m);
                    case 15 -> calls.call(() -> {
                        for (Map.Entry<String, Integer> e : m.entrySet()) {
                            if (e.getValue() == v) {
                                e.setValue(v + 1);
                                m.remove("none");
                                m.put("new" + v, v);
                            }
                        }
                        return m.hashCode();
                    }, m);
                    default -> calls.call(() -> m instanceof NavigableMap<String, Integer> n
                            ? n.floorKey(k) + n.higherEntry(k) + n.headMap(k, true) + n.descendingMap().tailMap(k) + n.pollFirstEntry()
                            : m.equals(new HashMap<>(m)) + " " + m.keySet().retainAll(new ArrayList<>(m.keySet())), m);
                }
            }
        });
        EnumMap<Day, String> days = new EnumMap<>(Day.class);
        days.put(Day.SUN, "s");
        days.put(Day.MON, "m");
        line("EnumMap", () -> days + " " + days.remove(Day.MON) + days.containsKey(Day.MON) + days);
        line("EnumSet", () -> EnumSet.range(Day.TUE, Day.FRI) + " " + EnumSet.complementOf(EnumSet.of(Day.SAT)) + " " + EnumSet.noneOf(Day.class));
        BitSet bits = new BitSet();
        Random r = new Random(5);
        Calls calls = new Calls("BitSet");
        for (int i = 0; i < 300; i++) {
            int a = r.nextInt(200), b = a + r.nextInt(80);
            switch (r.nextInt(6)) {
                case 0 -> calls.call(() -> { bits.set(a); return bits.cardinality(); }, bits);
                case 1 -> calls.call(() -> { bits.flip(a, b); return bits.length(); }, bits);
                case 2 -> calls.call(() -> { bits.clear(a, b); return bits.nextSetBit(a); }, bits);
                case 3 -> calls.call(() -> bits.nextClearBit(a) + " " + bits.previousSetBit(b) + " " + bits.previousClearBit(b), bits);
                case 4 -> calls.call(() -> bits.get(a, b), bits);
                default -> calls.call(() -> { BitSet o = BitSet.valueOf(new long[] {a * 0x123456789L, b}); bits.xor(o); return bits.intersects(o) + " " + bits.hashCode(); }, bits);
            }
        }
    }

    private static void utilities() {
        Random r = new Random(13);
        for (int n : new int[] {0, 1, 5, 31, 47, 200, 700}) {
            int[] ints = r.ints(n, -50, 50).toArray();
            line("sort ints " + n, () -> { int[] a = ints.clone(); Arrays.sort(a); return Arrays.hashCode(a) + " " + Arrays.binarySearch(a, 7); });
            line("sort doubles " + n, () -> { double[] a = Arrays.stream(ints).mapToDouble(i -> i == 3 ? Double.NaN : i == 4 ? -0.0 : i / 7.0).toArray(); Arrays.sort(a); return Arrays.toString(a).hashCode(); });
            line("sort bytes, chars " + n, () -> { byte[] a = new byte[n]; char[] c = new char[n]; for (int i = 0; i < n; i++) { a[i] = (byte) (ints[i] * 3); c[i] = (char) (ints[i] + 99); } Arrays.sort(a); Arrays.sort(c); return Arrays.hashCode(a) + " " + Arrays.hashCode(c); });
            line("sort longs " + n, () -> { long[] a = Arrays.stream(ints).asLongStream().toArray(); Arrays.sort(a, n / 3, n); return Arrays.hashCode(a); });
            line("sort objects, stable " + n, () -> { String[] a = Arrays.stream(ints).mapToObj(i -> i / 10 + "." + i).toArray(String[]::new); Arrays.sort(a, Comparator.comparing(s -> s.charAt(0))); return Arrays.hashCode(a); });
            line("shuffle, rotate, swap " + n, () -> { List<Integer> l = Arrays.stream(ints).boxed().collect(Collectors.toList()); Collections.shuffle(l, new Random(1)); Collections.rotate(l, 7); Collections.reverse(l); return l.hashCode() + " " + (n == 0 ? "" : Collections.min(l) + " " + Collections.max(l) + " " + Collections.frequency(l, 1)); });
        }
        line("a comparator that contradicts itself", () -> { Integer[] a = r.ints(100, 0, 99).boxed().toArray(Integer[]::new); int[] n = new int[1]; Arrays.sort(a, (x, y) -> n[0]++ % 3 - 1); return Arrays.hashCode(a); });
        line("equals, mismatch, compare", () -> Arrays.mismatch(new int[] {1, 2, 3}, new int[] {1, 2, 4}) + " " + Arrays.compare(new byte[] {1, -2}, new byte[] {1, 2}) + " " + Arrays.compareUnsigned(new byte[] {1, -2}, new byte[] {1, 2})
                + " " + Arrays.equals(new double[] {0.0, Double.NaN}, new double[] {-0.0, Double.NaN}) + " " + Arrays.equals(new long[40], 3, 9, new long[40], 5, 11));
        line("copyOf, fill, setAll, prefix", () -> { int[] a = Arrays.copyOf(new int[] {1, 2}, 6); Arrays.fill(a, 3, 5, 9); int[] b = new int[6]; Arrays.setAll(b, i -> i * i); Arrays.parallelPrefix(b, Integer::sum); return Arrays.toString(a) + Arrays.toString(b) + Arrays.toString(Arrays.copyOfRange(b, 4, 9)); });
        line("immutable ones", () -> new TreeSet<>(Set.of(3, 1, 2)) + " " + List.of(1, 2, 3).indexOf(2) + " " + new TreeMap<>(Map.of("a", 1, "b", 2)) + " " + List.copyOf(List.of(1)));
        line("immutable, add", () -> List.of(1).add(2));
        line("immutable, null", () -> List.of(1, null));
        line("immutable, twice", () -> Set.of(1, 1));
        line("immutable, contains null", () -> List.of(1).contains(null));
        line("unmodifiable", () -> Collections.unmodifiableList(new ArrayList<>(List.of(1))).remove(0));
        line("nCopies, disjoint, singleton", () -> Collections.nCopies(3, "x") + " " + Collections.disjoint(List.of(1), List.of(2)) + " " + Collections.singletonMap(1, 2) + Collections.emptyList());
        line("checked", () -> { @SuppressWarnings("unchecked") List<Object> l = (List<Object>) (List<?>) Collections.checkedList(new ArrayList<>(), String.class); return l.add(1); });
        line("Random", () -> { Random x = new Random(99); return x.nextInt() + " " + x.nextLong() + " " + x.nextDouble() + " " + x.nextFloat() + " " + x.nextGaussian() + " " + x.nextBoolean() + " " + x.nextInt(5, 1000) + " " + x.ints(3).sum(); });
        line("SplittableRandom", () -> { SplittableRandom x = new SplittableRandom(99); return x.nextInt() + " " + x.split().nextLong() + " " + x.nextDouble(3, 4) + " " + x.nextLong(1L << 40); });
        line("StringTokenizer", () -> { StringTokenizer t = new StringTokenizer("a,b;;c", ",;", true); StringBuilder b = new StringBuilder(); while (t.hasMoreTokens()) { b.append(t.countTokens()).append(t.nextToken()); } return b; });
        line("UUID", () -> UUID.nameUUIDFromBytes(new byte[] {1, 2}) + " " + UUID.fromString("123e4567-e89b-12d3-a456-426614174000").version() + " " + new UUID(5, 6).compareTo(new UUID(5, 7)));
        line("Base64", () -> Base64.getEncoder().encodeToString("any carnal pleas\u00e9".getBytes(StandardCharsets.UTF_8)) + " " + new String(Base64.getMimeDecoder().decode("YW55\r\nIGNh"), StandardCharsets.US_ASCII) + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[] {-1, -2, -3, -4}));
        line("Base64 refused", () -> Base64.getDecoder().decode("YW5?"));
        line("Objects, Optional", () -> java.util.Objects.hash(1, "a", null) + " " + java.util.Objects.requireNonNullElse(null, 4) + Optional.of(3).map(x -> x + 1).filter(x -> x > 9).or(() -> Optional.of(0)) + OptionalInt.empty());
        line("HexFormat", () -> HexFormat.ofDelimiter(":").withUpperCase().formatHex(new byte[] {1, -1, 100}) + Arrays.toString(HexFormat.of().parseHex("00ff7f")));
    }

    private static void streams() {
        Supplier<Stream<Integer>> s = () -> new Random(2).ints(60, 0, 30).boxed();
        line("map, filter, sorted, distinct", () -> s.get().map(x -> x * 3 % 17).filter(x -> x % 2 == 0).sorted().distinct().toList());
        line("grouping", () -> s.get().collect(Collectors.groupingBy(x -> x % 5, TreeMap::new, Collectors.mapping(x -> x / 5, Collectors.toList()))));
        line("partitioning", () -> s.get().collect(Collectors.partitioningBy(x -> x > 15, Collectors.counting())));
        line("joining", () -> s.get().map(String::valueOf).collect(Collectors.joining(",", "[", "]")));
        line("toMap", () -> s.get().collect(Collectors.toMap(x -> x, x -> 1, Integer::sum)));
        line("toMap, a key twice", () -> Stream.of(1, 1).collect(Collectors.toMap(x -> x, x -> "v" + x)));
        line("summarizing", () -> s.get().collect(Collectors.summarizingInt(x -> x)) + " " + s.get().collect(Collectors.averagingDouble(x -> x / 7.0)));
        line("teeing", () -> s.get().collect(Collectors.teeing(Collectors.counting(), Collectors.minBy(Comparator.naturalOrder()), (a, b) -> a + " " + b)));
        line("flatMap, limit, skip", () -> s.get().flatMap(x -> IntStream.range(0, x % 4).boxed()).skip(5).limit(20).toList());
        line("mapMulti, takeWhile, dropWhile", () -> s.get().<Integer>mapMulti((x, to) -> { to.accept(x); to.accept(-x); }).takeWhile(x -> x < 28).dropWhile(x -> x != 0).toList());
        line("iterate", () -> Stream.iterate(1, x -> x < 1000, x -> x * 3).reduce(0, Integer::sum));
        line("matches", () -> s.get().anyMatch(x -> x == 7) + " " + s.get().allMatch(x -> x < 30) + " " + s.get().noneMatch(x -> x == 30) + " " + s.get().findFirst());
        line("used twice", () -> { Stream<Integer> x = s.get(); x.count(); return x.count(); });
        line("peek and count", () -> { int[] n = new int[1]; long c = s.get().peek(x -> n[0]++).filter(x -> x > 3).count(); return c + " " + n[0]; });
        line("primitive", () -> IntStream.rangeClosed(1, 20).mapToObj(Integer::toHexString).collect(Collectors.joining()) + " " + IntStream.of(3, 1, 2).sorted().boxed().toList() + " " + new Random(1).doubles(5).sum() + " " + IntStream.range(0, 9).average());
        line("concat", () -> Stream.concat(Stream.of(1), s.get().limit(3)).toArray().length);
        line("spliterator", () -> { Spliterator<Integer> a = new ArrayList<>(List.of(1, 2, 3, 4, 5)).spliterator(); Spliterator<Integer> b = a.trySplit(); return a.estimateSize() + " " + b.estimateSize() + " " + a.characteristics(); });
        line("onClose", () -> { StringBuilder b = new StringBuilder(); try (Stream<Integer> x = Stream.of(1).onClose(() -> b.append("closed"))) { b.append(x.count()); } return b; });
    }

    private static final String[] TEXTS = {"", " ", "a", "A", "abc", "ABC", "abcabcabc", " \t trimmed \u2003", "Stra\u00dfe", "\u0130stanbul", "\u00e9t\u00e9", "\u03c3\u03af\u03c3\u03c5\u03c6\u03bf\u03c2",
        "\ud83d\ude00 smile", "\ud83d", "\ude00", "line one\nline two\r\nthree\r", "a,b,,c,,", "%s and %d", "123", "-7", "1e3", "0x1F", "null", "\0nul", "x".repeat(70), "caf\u00e9".repeat(20), "\u4e2d\u6587\u5b57".repeat(12)};

    private static void strings() {
        for (int i = 0; i < TEXTS.length; i++) {
            String s = TEXTS[i];
            String n = "text " + i + " ";
            line(n + "itself", () -> s.length() + " " + s.hashCode() + " " + s.isEmpty() + s.isBlank() + " " + s.codePointCount(0, s.length()) + " " + s.codePoints().sum() + " " + s.chars().sum());
            line(n + "cases", () -> s.toUpperCase(Locale.ROOT) + "|" + s.toLowerCase(Locale.ROOT) + "|" + s.toUpperCase(Locale.forLanguageTag("tr")) + "|" + s.toLowerCase(Locale.forLanguageTag("lt")));
            line(n + "trims", () -> "[" + s.trim() + "|" + s.strip() + "|" + s.stripLeading() + "|" + s.stripTrailing() + "|" + s.stripIndent() + "|" + s.indent(2) + "]");
            line(n + "translateEscapes, lines", () -> s.lines().toList() + s.translateEscapes());
            for (var set : List.of(StandardCharsets.UTF_8, StandardCharsets.ISO_8859_1, StandardCharsets.US_ASCII, StandardCharsets.UTF_16, StandardCharsets.UTF_16LE)) {
                line(n + set, () -> { byte[] b = s.getBytes(set); return Arrays.hashCode(b) + " " + b.length + " " + new String(b, set).equals(s) + " " + new String(b, StandardCharsets.UTF_8).hashCode(); });
            }
            line(n + "numbers", () -> told(() -> Integer.parseInt(s)) + told(() -> Long.decode(s)) + told(() -> Double.parseDouble(s)) + told(() -> new BigDecimal(s)));
            line(n + "splits", () -> Arrays.toString(s.split(",")) + Arrays.toString(s.split(",", -1)) + Arrays.toString(s.split("")) + Arrays.toString(s.split("\\s+", 2)) + Arrays.toString(s.splitWithDelimiters("[ab]", 3)));
            line(n + "chars", () -> s.charAt(1) + " " + s.codePointAt(0) + " " + s.codePointBefore(1) + " " + s.offsetByCodePoints(0, 1) + " " + Arrays.hashCode(s.toCharArray()));
            line(n + "format", () -> String.format("%-10s|%10.3s|%S|%c|%h", s, s, s, s.isEmpty() ? ' ' : s.charAt(0), s));
            StringBuilder pairs = new StringBuilder();
            for (String o : TEXTS) {
                pairs.append(told(() -> s.compareTo(o) + " " + s.compareToIgnoreCase(o) + " " + s.equalsIgnoreCase(o) + " " + s.indexOf(o) + " " + s.lastIndexOf(o) + " " + s.startsWith(o) + s.endsWith(o) + s.contains(o)
                        + " " + s.indexOf(o, 2) + " " + s.regionMatches(true, 0, o, 0, 2) + s.contentEquals(new StringBuilder(o)) + " " + s.replace(o, "<>").hashCode() + " " + s.concat(o).hashCode()
                        + " " + String.join(o, "p", s, "q").hashCode())).append(';');
            }
            line(n + "with every other", () -> pairs.toString().hashCode());
        }
        line("interned", () -> new String("abc").intern() == "abc");
        line("repeat of less than nothing", () -> "a".repeat(-1));
        line("substring outside", () -> "abc".substring(2, 1));
        line("valueOf", () -> String.valueOf((Object) null) + String.valueOf(new char[] {'a', 'b'}) + String.valueOf(1.0f) + String.valueOf(true) + String.copyValueOf(new char[] {'a', 'b', 'c'}, 1, 2));
        line("formats", () -> String.format(Locale.US, "%05d|%+d|%x|%X|%o|%,d|%(d|%e|%.3f|%g|%a|%b|%n|%%|%2$s", 42, -42, 255, 255, 8, 1234567, -5, 12345.678, 2.0 / 3, 0.0001234, 1.0, null));
        line("a format refused", () -> String.format("%d", "x"));
        line("a format with too little", () -> String.format("%s %s", 1));
        line("switch", () -> { StringBuilder b = new StringBuilder(); for (String s : new String[] {"Aa", "BB", "C", ""}) { b.append(switch (s) { case "Aa" -> 1; case "BB" -> 2; case "" -> 3; default -> 4; }); } return b; });
        for (double d : new double[] {0, -0.0, 1, 0.1, 100, 1e7, 1.0E-5, 123456789.125, Double.MIN_VALUE, Double.MAX_VALUE, 2e-3, 1.0 / 3, Double.NaN, Double.NEGATIVE_INFINITY, 9007199254740993.0, 5e-324, 2.2250738585072014E-308}) {
            line("double " + Double.doubleToLongBits(d), () -> d + " " + (float) d + " " + Double.toHexString(d) + " " + Double.parseDouble(Double.toString(d)) + " " + String.format(Locale.ROOT, "%.2f %.10e", d, d));
        }
    }

    private static void builders() {
        for (boolean wide : new boolean[] {false, true}) {
            StringBuilder b = new StringBuilder(1);
            StringBuffer f = new StringBuffer();
            Random r = new Random(17);
            Calls calls = new Calls(wide ? "wide" : "narrow");
            for (int i = 0; i < 1000; i++) {
                int at = r.nextInt(14) - 1, to = at + r.nextInt(5);
                String s = TEXTS[r.nextInt(wide ? 14 : 8)];
                switch (r.nextInt(16)) {
                    case 0, 1 -> calls.call(() -> b.append(s).length(), b.length());
                    case 2 -> calls.call(() -> b.insert(at, s).hashCode() * 0, b.length());
                    case 3 -> calls.call(() -> b.delete(at, to).toString(), b.length());
                    case 4 -> calls.call(() -> b.deleteCharAt(at).toString(), b.length());
                    case 5 -> calls.call(() -> b.replace(at, to, s).toString(), b.length());
                    case 6 -> calls.call(() -> b.reverse().toString(), b.length());
                    case 7 -> calls.call(() -> { b.setCharAt(at, wide ? '\u4e2d' : 'z'); return b.toString(); }, b.length());
                    case 8 -> calls.call(() -> b.append(at).append(to * 1.5).append((char) ('a' + to)).append((Object) null).append(at > 3).append(at * 10000000000L), b.length());
                    case 9 -> calls.call(() -> b.indexOf(s) + " " + b.lastIndexOf(s, to), b.length());
                    case 10 -> calls.call(() -> { if (b.length() > 90) { b.setLength(to); } return b.toString(); }, b.length());
                    case 11 -> calls.call(() -> b.appendCodePoint(wide ? 0x1F600 + at : 65 + to).toString(), b.length());
                    case 12 -> calls.call(() -> b.compareTo(new StringBuilder(s)) + " " + b.codePointAt(at), b.length());
                    case 13 -> calls.call(() -> { char[] c = new char[6]; b.getChars(at, to, c, 1); return c; }, b.length());
                    case 14 -> calls.call(() -> f.append(b, at, to).insert(0, s).toString().hashCode(), f.length());
                    default -> calls.call(() -> b.repeat(s, at).length() + b.substring(at), b.length());
                }
            }
        }
    }

    private static void patterns() {
        String[] patterns = {"a", "a*", "(a|b)*c", "^\\w+", "\\s+$", "(?i)ABC", "([a-z])\\1", "(?<first>\\w)(?<second>\\w)?", "[^\\p{L}]+", "(?s).*?e", "\\bl\\w*", "(a(b)?)+", "x{3,5}?", "(?<=a)b", "(?!a)\\w", "\\p{Lu}", "[a-c&&[^b]]", "(?m)^t.*$", "\\R", "\\X", "(*", "[z-a]", "a{99999999999}"};
        for (String p : patterns) {
            for (int i = 0; i < TEXTS.length; i++) {
                String s = TEXTS[i];
                line(p + " in " + i, () -> {
                    Matcher m = Pattern.compile(p).matcher(s);
                    StringBuilder b = new StringBuilder().append(m.matches()).append(m.lookingAt()).append(m.reset().replaceAll("<$0>").hashCode());
                    m.reset();
                    while (m.find()) {
                        b.append(' ').append(m.start()).append('-').append(m.end());
                        for (int g = 1; g <= m.groupCount(); g++) {
                            b.append(',').append(m.group(g));
                        }
                    }
                    return b.append(m.hitEnd());
                });
            }
        }
        line("replaceAll with groups", () -> "john smith".replaceAll("(\\w+) (\\w+)", "$2, $1") + "aXbX".replaceFirst("X", "\\$"));
        line("a group there isn't", () -> "a".replaceAll("a", "$1"));
        line("quoted", () -> Pattern.quote("a.b\\E") + " " + "xa.b\\E".split(Pattern.quote("a.b\\E")).length + " " + Matcher.quoteReplacement("$1\\"));
        line("results", () -> Pattern.compile("\\d+").matcher("1 22 333").results().map(m -> m.group()).toList() + " " + Pattern.compile(",").splitAsStream("a,b").toList() + Pattern.compile("b").asPredicate().test("abc"));
    }

    private static void characters() {
        for (int from = 0; from < 0x20000; from += from < 0x3000 ? 0x100 : 0x1000) {
            int start = from;
            line("from " + Integer.toHexString(from), () -> {
                int h = 0;
                for (int c = start; c < start + 0x100; c++) {
                    h = h * 31 + Character.getType(c);
                    h = h * 31 + Character.toUpperCase(c) + 7 * Character.toLowerCase(c) + 13 * Character.toTitleCase(c);
                    h = h * 31 + Character.digit(c, 36) + 3 * Character.getNumericValue(c) + Character.getDirectionality(c);
                    h = h * 31 + (Character.isLetter(c) ? 1 : 0) + (Character.isDigit(c) ? 2 : 0) + (Character.isWhitespace(c) ? 4 : 0) + (Character.isSpaceChar(c) ? 8 : 0) + (Character.isJavaIdentifierStart(c) ? 16 : 0)
                            + (Character.isJavaIdentifierPart(c) ? 32 : 0) + (Character.isIdentifierIgnorable(c) ? 64 : 0) + (Character.isAlphabetic(c) ? 128 : 0) + (Character.isIdeographic(c) ? 256 : 0) + (Character.isMirrored(c) ? 512 : 0)
                            + (Character.isISOControl(c) ? 1024 : 0) + (Character.isEmoji(c) ? 2048 : 0) + (Character.isDefined(c) ? 4096 : 0);
                }
                return h;
            });
        }
        line("blocks and scripts", () -> Character.UnicodeBlock.of('\u4e2d') + " " + Character.UnicodeScript.of('\u03b1') + " " + Character.toString(0x1F600));
    }

    private static void big() {
        Random r = new Random(23);
        for (int bits : new int[] {1, 31, 64, 200, 700}) {
            BigInteger a = new BigInteger(bits, r).subtract(BigInteger.valueOf(5)), b = new BigInteger(bits / 2 + 1, r).add(BigInteger.ONE), m = b.add(BigInteger.TEN).setBit(0);
            line("BigInteger " + bits, () -> a.add(b).hashCode() + " " + a.multiply(b).hashCode() + " " + a.multiply(a).hashCode() + " " + Arrays.toString(a.divideAndRemainder(b)).hashCode() + " " + a.mod(b).hashCode() + " " + a.gcd(b)
                    + " " + a.shiftLeft(77).hashCode() + " " + a.shiftRight(13).hashCode() + " " + a.xor(b).hashCode() + " " + a.not().bitCount() + " " + a.negate().bitLength() + " " + a.abs().sqrt().hashCode() + " " + a.compareTo(b) + " " + a.doubleValue() + " " + a.longValue());
            line("BigInteger text " + bits, () -> a.toString().hashCode() + " " + a.toString(36).hashCode() + " " + new BigInteger(a.toString(16), 16).equals(a) + " " + new BigInteger(a.toByteArray()).equals(a));
            line("modPow, modInverse " + bits, () -> a.mod(m).modPow(BigInteger.valueOf(65537), m).hashCode() + " " + told(() -> a.modInverse(m).hashCode()) + " " + told(() -> b.isProbablePrime(1) || true));
            BigDecimal d = new BigDecimal(a, bits % 13), e = new BigDecimal(b, 3);
            line("BigDecimal " + bits, () -> d.add(e).hashCode() + " " + d.multiply(e).hashCode() + " " + d.divide(e, MathContext.DECIMAL64) + " " + d.setScale(1, RoundingMode.HALF_EVEN).hashCode() + " " + d.stripTrailingZeros().scale() + " " + d.round(new MathContext(5)) + " " + d.toEngineeringString().hashCode()
                    + " " + d.toPlainString().hashCode() + " " + d.abs().sqrt(MathContext.DECIMAL128) + " " + d.remainder(e).hashCode() + " " + d.compareTo(e) + " " + d.doubleValue() + " " + d.floatValue());
        }
        line("a division without an end", () -> BigDecimal.ONE.divide(new BigDecimal(3)));
        line("division by zero", () -> BigInteger.ONE.divide(BigInteger.ZERO));
        for (RoundingMode mode : RoundingMode.values()) {
            line("rounding " + mode, () -> { StringBuilder b = new StringBuilder(); for (String s : new String[] {"5.5", "2.5", "1.1", "-1.0", "-1.6", "-2.5"}) { b.append(told(() -> new BigDecimal(s).setScale(0, mode))).append(' '); } return b; });
        }
        line("nextProbablePrime", () -> BigInteger.valueOf(1000003).nextProbablePrime());
        line("factorial", () -> { BigInteger x = BigInteger.ONE; for (int i = 1; i <= 200; i++) { x = x.multiply(BigInteger.valueOf(i)); } return x.toString().hashCode() + " " + x.bitLength(); });
    }
}
