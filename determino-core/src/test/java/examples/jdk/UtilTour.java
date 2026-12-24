package examples.jdk;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** Everyday use of java.util, a line for each part of it. */
public final class UtilTour {
    private UtilTour() {}

    enum Colour {
        RED,
        GREEN,
        BLUE
    }

    record Point(int x, String name) {}

    private static String only;

    private static String line(String name, Callable<Object> part) {
        if (only != null && !only.equals(name)) {
            return name;
        }
        try {
            return name + "=" + part.call();
        } catch (Throwable e) {
            while (e.getCause() != null) {
                e = e.getCause();
            }
            return name + "!" + e.toString().lines().findFirst().orElse("");
        }
    }

    /** The part of this name alone, or every part if null. */
    public static String tour(String part) {
        only = part;
        List<String> r = new ArrayList<>();
        r.add(line("sequencedMap", () -> {
            LinkedHashMap<String, Integer> m = new LinkedHashMap<>();
            m.put("a", 1);
            m.put("b", 2);
            m.putFirst("z", 0);
            return m.firstEntry() + " " + m.lastEntry() + " " + m.reversed() + " " + m.pollFirstEntry() + " " + m
                    + m.sequencedKeySet().getLast();
        }));
        r.add(line("treeMap", () -> {
            TreeMap<String, Integer> m = new TreeMap<>(Comparator.reverseOrder());
            m.putAll(Map.of("a", 1, "b", 2, "c", 3));
            return m + " " + m.firstEntry() + m.headMap("a") + m.descendingMap() + m.pollLastEntry() + m.floorKey("bb");
        }));
        r.add(line("enumMap", () -> {
            EnumMap<Colour, Integer> m = new EnumMap<>(Colour.class);
            m.put(Colour.BLUE, 1);
            m.put(Colour.RED, 2);
            return m + " " + new EnumMap<>(Map.of(TimeUnit.DAYS, 1)) + m.containsKey(Colour.GREEN);
        }));
        r.add(line("enumSet", () -> EnumSet.allOf(Colour.class) + " " + EnumSet.complementOf(EnumSet.of(Colour.RED)) + " "
                + EnumSet.range(Colour.RED, Colour.GREEN) + EnumSet.noneOf(TimeUnit.class)));
        r.add(line("sort", () -> {
            String[] a = {"b", "C", "a"};
            Arrays.sort(a, String.CASE_INSENSITIVE_ORDER);
            Integer[] n = {3, 1, 2};
            Arrays.sort(n, Collections.reverseOrder());
            List<Point> points = new ArrayList<>(List.of(new Point(2, "b"), new Point(1, "z"), new Point(2, "a")));
            points.sort(Comparator.comparingInt(Point::x).thenComparing(Point::name));
            Collections.sort(points, Comparator.comparing(Point::name));
            Object[] natural = {"y", "x"};
            Arrays.sort(natural);
            return Arrays.toString(a) + Arrays.toString(n) + points + Arrays.toString(natural);
        }));
        r.add(line("arrays", () -> Arrays.stream(new int[] {1, 2, 3}).sum() + " " + Arrays.asList(1, 2).indexOf(2)
                + Arrays.toString(Arrays.copyOf(new String[] {"a"}, 2)) + Arrays.equals(new int[] {1}, new int[] {1})
                + Arrays.deepToString(new Object[] {new int[] {1}, "x"}) + Arrays.binarySearch(new int[] {1, 5}, 5)));
        r.add(line("joiner", () -> {
            StringJoiner j = new StringJoiner(", ", "{", "}").setEmptyValue("none");
            String empty = j.toString();
            StringJoiner other = new StringJoiner("-");
            other.add("p").add("q");
            return empty + j.add("a").add("b").merge(other) + j.length() + String.join("/", List.of("x", "y"));
        }));
        r.add(line("hexFormat", () -> HexFormat.of().formatHex(new byte[] {1, (byte) 0xAB}) + " "
                + HexFormat.ofDelimiter(":").withUpperCase().formatHex(new byte[] {1, (byte) 0xAB, 7})
                + HexFormat.of().parseHex("ff00").length + HexFormat.of().toHexDigits((byte) 9)));
        r.add(line("uuid", () -> {
            UUID u = UUID.nameUUIDFromBytes("determino".getBytes(StandardCharsets.UTF_8));
            return u + " " + u.equals(UUID.fromString(u.toString())) + new UUID(1, 2) + UUID.randomUUID().toString().length();
        }));
        r.add(line("base64", () -> {
            String s = Base64.getEncoder().encodeToString("some bytes".getBytes(StandardCharsets.UTF_8));
            return s + new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8)
                    + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[] {-1, -2});
        }));
        r.add(line("format", () -> String.format(Locale.ROOT, "%5d|%-5s|%05.2f|%x|%,d|%b|%c|%s", 42, "ab", 3.14159, 255, 1234567,
                true, 'c', List.of(1)) + new Formatter(Locale.ROOT).format("%s %d", "f", 1)));
        r.add(line("scanner", () -> {
            Scanner s = new Scanner("12 word 3.5\nline two").useLocale(Locale.ROOT);
            return s.nextInt() + s.next() + s.nextDouble() + s.nextLine() + s.nextLine() + s.hasNext();
        }));
        r.add(line("collections", () -> {
            List<Integer> l = new ArrayList<>(List.of(1, 2, 3, 4));
            Collections.rotate(l, 1);
            Collections.swap(l, 0, 3);
            return l + " " + Collections.max(l) + Collections.nCopies(2, "n") + Collections.frequency(l, 1)
                    + Collections.unmodifiableList(l).getClass().getSimpleName() + Collections.synchronizedMap(new TreeMap<>(Map.of(1, 2)))
                    + Collections.emptyList() + Collections.singletonMap("k", "v") + Collections.disjoint(l, List.of(9));
        }));
        r.add(line("deques", () -> {
            ArrayDeque<Integer> d = new ArrayDeque<>(List.of(1, 2, 3));
            d.push(0);
            LinkedList<Integer> l = new LinkedList<>(d);
            l.removeLast();
            PriorityQueue<Integer> p = new PriorityQueue<>(Comparator.reverseOrder());
            p.addAll(d);
            Stack<String> s = new Stack<>();
            s.push("s");
            return d + " " + l.reversed() + p.poll() + p.poll() + s.peek() + new Vector<>(d).elementAt(1) + d.pollLast();
        }));
        r.add(line("bitSet", () -> {
            BitSet b = new BitSet();
            b.set(1, 4);
            b.clear(2);
            return b + " " + b.cardinality() + b.nextClearBit(1) + Arrays.toString(b.toByteArray());
        }));
        r.add(line("streams", () -> Stream.of("bb", "a", "cc").sorted().collect(Collectors.joining("|"))
                + Stream.of("bb", "a", "cc").collect(Collectors.groupingBy(String::length, TreeMap::new, Collectors.toList()))
                + IntStream.range(0, 5).boxed().collect(Collectors.partitioningBy(i -> i % 2 == 0))
                + Stream.of(1, 2, 3).toList() + Stream.of(3, 1).sorted(Comparator.reverseOrder()).toList()
                + IntStream.rangeClosed(1, 4).summaryStatistics() + Stream.iterate(1, i -> i * 2).limit(4).reduce(0, Integer::sum)
                + Stream.of(Colour.values()).collect(Collectors.toMap(c -> c, Colour::ordinal, (a, b) -> a, () -> new EnumMap<>(Colour.class)))
                + Stream.of("x", "x").distinct().count() + Stream.of("k").collect(Collectors.toUnmodifiableSet())));
        r.add(line("optional", () -> Optional.of("o").map(String::length) + " " + Optional.empty().isPresent()
                + OptionalInt.of(3) + Optional.ofNullable((String) null).orElse("else")));
        r.add(line("properties", () -> {
            Properties p = new Properties();
            p.load(new java.io.StringReader("a=1\nb : two\n# c\n"));
            p.setProperty("c", "3");
            return new TreeMap<>(p) + p.getProperty("d", "none") + p.stringPropertyNames().size();
        }));
        r.add(line("random", () -> new Random(7).nextInt(100) + " " + new Random(7).ints(3, 0, 10).boxed().toList()
                + new SplittableRandom(7).nextInt(100)));
        r.add(line("dates", () -> {
            Calendar c = new GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.ROOT);
            c.setTimeInMillis(0);
            c.add(Calendar.DAY_OF_MONTH, 40);
            return c.get(Calendar.YEAR) + "-" + c.get(Calendar.MONTH) + "-" + c.get(Calendar.DAY_OF_MONTH) + new Date(5).getTime()
                    + new SimpleTimeZone(3600000, "X").getRawOffset();
        }));
        r.add(line("locale", () -> Locale.forLanguageTag("en-NZ").getCountry() + Locale.ROOT + Currency.getInstance("NZD")
                + Locale.of("fr", "FR").toLanguageTag()));
        r.add(line("tokenizer", () -> {
            StringTokenizer t = new StringTokenizer("a,b", ",");
            return t.countTokens() + t.nextToken() + t.nextToken();
        }));
        r.add(line("services", () -> {
            int n = 0;
            for (Object o : ServiceLoader.load(java.nio.file.spi.FileSystemProvider.class)) {
                n++;
            }
            return n > 0;
        }));
        r.add(line("maps", () -> {
            Map<String, Integer> m = new HashMap<>();
            m.merge("a", 1, Integer::sum);
            m.merge("a", 1, Integer::sum);
            m.computeIfAbsent("b", String::length);
            m.computeIfPresent("b", (k, v) -> null);
            WeakHashMap<String, Integer> w = new WeakHashMap<>(m);
            IdentityHashMap<String, Integer> i = new IdentityHashMap<>(m);
            Hashtable<String, Integer> h = new Hashtable<>(m);
            return m + " " + w + i + h + Map.entry("e", 1) + Map.ofEntries(Map.entry("f", 2)) + Map.copyOf(m)
                    + new AbstractMap.SimpleEntry<>("s", 1) + m.entrySet().iterator().next().getValue();
        }));
        r.add(line("lists", () -> {
            List<String> l = new ArrayList<>(List.of("c", "a", "b"));
            l.removeIf("a"::equals);
            l.replaceAll(String::toUpperCase);
            ListIterator<String> i = l.listIterator();
            i.next();
            i.add("new");
            l.subList(0, 1).clear();
            return l + " " + l.getFirst() + l.reversed() + l.equals(List.of("new", "B")) + List.copyOf(l).contains("B")
                    + new TreeSet<>(l).first() + new LinkedHashSet<>(l).reversed() + Objects.requireNonNullElse(null, "d");
        }));
        r.add(line("throwing", () -> {
            try {
                List.of(1).add(2);
                return "added";
            } catch (UnsupportedOperationException e) {
                Iterator<Integer> i = new ArrayList<>(List.of(1)).iterator();
                i.next();
                try {
                    return i.next();
                } catch (NoSuchElementException none) {
                    return "refused, none";
                }
            }
        }));
        r.removeIf(l -> l.matches("\\w+"));
        return String.join("\n", r);
    }
}
