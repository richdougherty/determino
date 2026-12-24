package examples.jdk;

import java.math.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import java.util.regex.*;
import java.util.stream.*;

/**
 * Everyday uses of the JDK by two threads at once that no run may report: in each method both threads only read an object
 * they share, use one made for sharing, or use objects of their own.
 */
public class EverydayReading {
    interface Look {
        Object get() throws Exception;
    }

    enum E {
        A,
        B
    }

    record P(int x, List<Integer> l) {}

    /** "same", or what the two threads saw if it differed. */
    private static String both(Look look) throws Exception {
        Object[] seen = new Object[2];
        Thread[] threads = new Thread[2];
        for (int i = 0; i < 2; i++) {
            int me = i;
            threads[i] = new Thread(() -> {
                try {
                    seen[me] = look.get();
                } catch (Exception e) {
                    seen[me] = e;
                }
            });
            threads[i].start();
        }
        threads[0].join();
        threads[1].join();
        return ("" + seen[0]).equals("" + seen[1]) && !(seen[0] instanceof Exception)
                ? "same"
                : seen[0] + ", " + seen[1];
    }

    public static String hashMap() throws Exception {
        var q = new HashMap<>(Map.of(1, 1));
        return both(() -> q.get(1) + q.size() + "" + q.containsKey(2) + q.keySet() + q.entrySet() + q.values()
                + q.hashCode() + q);
    }

    public static String arrayList() throws Exception {
        var q = new ArrayList<>(List.of(1, 2));
        return both(() -> {
            int n = 0;
            for (int i : q) n += i;
            return n + "" + q.get(0) + q.contains(2) + q.indexOf(2)
                    + q.stream().map(x -> x + 1).toList() + q.subList(0, 1) + q.toArray().length + q.equals(List.of());
        });
    }

    public static String treeMap() throws Exception {
        var q = new TreeMap<>(Map.of(1, 1, 2, 2));
        return both(() -> q.firstKey() + "" + q.headMap(2) + q.descendingMap() + q.floorEntry(1) + q.navigableKeySet());
    }

    public static String linkedMap() throws Exception {
        var q = new LinkedHashMap<>(Map.of(1, 1));
        return both(() -> q.get(1) + "" + q.getOrDefault(3, 2) + q);
    }

    public static String sets() throws Exception {
        var q = new HashSet<>(Set.of(1));
        var t = new TreeSet<>(q);
        var l = new LinkedHashSet<>(q);
        return both(() -> q.contains(1) + "" + t.first() + l + t.tailSet(0));
    }

    public static String deques() throws Exception {
        var q = new ArrayDeque<>(List.of(1, 2));
        var l = new LinkedList<>(q);
        var p = new PriorityQueue<>(q);
        return both(() -> q.peek() + "" + q.peekLast() + l.getFirst() + l.get(1) + p.peek() + p.size() + q);
    }

    public static String enums() throws Exception {
        var q = new EnumMap<E, Integer>(Map.of(E.A, 1));
        var s = EnumSet.of(E.A);
        return both(() -> q.get(E.A) + "" + s.contains(E.B) + s + q + E.valueOf("A") + E.values().length);
    }

    public static String identity() throws Exception {
        var k = "a";
        var q = new IdentityHashMap<>(Map.of(k, 1));
        var b = new BitSet();
        b.set(3);
        return both(() -> q.get(k) + "" + b.get(3) + b.cardinality() + b.nextSetBit(0) + b);
    }

    public static String builder() throws Exception {
        var q = new StringBuilder("abc");
        return both(() -> q.toString() + q.length() + q.charAt(0) + q.indexOf("b"));
    }

    public static String pattern() throws Exception {
        var q = Pattern.compile("a(b*)");
        return both(() -> q.matcher("abb").replaceAll("$1")
                + q.split("xaby").length
                + "x,y".split(",").length
                + "a1".replaceAll("[0-9]+", ""));
    }

    public static String dates() throws Exception {
        var q = DateTimeFormatter.ISO_LOCAL_DATE;
        var f = DateTimeFormatter.ofPattern("yyyy MMM EEE", Locale.ENGLISH);
        return both(() -> q.format(LocalDate.of(2020, 1, 2))
                + f.format(LocalDate.of(2020, 1, 2))
                + LocalDate.parse("2020-01-01")
                + ZonedDateTime.of(2020, 1, 1, 1, 1, 1, 0, ZoneId.of("Europe/Paris"))
                + Duration.ofMillis(5));
    }

    public static String numbers() throws Exception {
        var q = new BigDecimal("1.50");
        var i = BigInteger.TEN.pow(30);
        return both(() -> q.add(q) + "" + i.multiply(i) + i + q.hashCode() + q.toPlainString() + i.bitLength()
                + String.format("%.2f %s %05d", 1.5, q, 3));
    }

    public static String random() throws Exception {
        var q = new Random(1);
        var s = new java.security.SecureRandom();
        return both(() -> {
            q.nextInt();
            s.nextInt();
            ThreadLocalRandom.current().nextInt();
            Math.random();
            UUID.randomUUID();
            return 0;
        });
    }

    public static String print() throws Exception {
        return both(() -> {
            System.out.print("");
            System.err.print("");
            return 0;
        });
    }

    public static String local() throws Exception {
        var q = ThreadLocal.withInitial(ArrayList<Integer>::new);
        return both(() -> {
            q.get().add(1);
            return q.get().size();
        });
    }

    public static String loggers() throws Exception {
        var q = java.util.logging.Logger.getLogger("a.b");
        return both(() -> {
            q.fine("x");
            return q.isLoggable(java.util.logging.Level.FINE)
                    + java.util.logging.Logger.getLogger("a.b").getName();
        });
    }

    public static String charsets() throws Exception {
        return both(() -> new String("aé".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)
                + Charset.forName("windows-1252").encode("é").remaining()
                + Base64.getEncoder().encodeToString(new byte[] {1})
                + HexFormat.of().formatHex(new byte[] {1}));
    }

    public static String digests() throws Exception {
        return both(() -> HexFormat.of()
                .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(new byte[3])));
    }

    public static String uris() throws Exception {
        var q = java.net.URI.create("http://a/b?c");
        var p = Path.of("/a/b");
        return both(() -> q.getPath()
                + q
                + q.hashCode()
                + p.getFileName()
                + p.resolve("c")
                + p.hashCode()
                + new java.net.URL("http://a/").getHost());
    }

    public static String files() throws Exception {
        var p = Files.writeString(Files.createTempFile("a", "b"), "x\ny");
        return both(() -> Files.readString(p)
                + Files.size(p)
                + Files.readAllLines(p)
                + Files.exists(p)
                + new String(new java.io.FileInputStream(p.toFile()).readAllBytes()));
    }

    public static String records() throws Exception {
        var q = new P(1, List.of(1));
        return both(() -> q.hashCode() + "" + q + q.equals(new P(1, List.of(1)))
                + Optional.of(q).map(P::x));
    }

    public static String wrappers() throws Exception {
        var q = new ArrayList<>(List.of(1));
        var u = Collections.unmodifiableList(q);
        var c = Collections.checkedList(q, Integer.class);
        var n = Collections.nCopies(2, 1);
        var rv = q.reversed();
        return both(() -> u.get(0) + "" + c.size() + n + rv + Collections.max(u) + Collections.frequency(u, 1)
                + Collections.binarySearch(u, 1));
    }

    public static String newSet() throws Exception {
        var q = Collections.newSetFromMap(new HashMap<Integer, Boolean>());
        q.add(1);
        var l = Collections.asLifoQueue(new ArrayDeque<>(List.of(1)));
        return both(() -> q.contains(1) + "" + l.peek() + q + l.size());
    }

    public static String asList() throws Exception {
        var q = Arrays.asList(1, 2);
        return both(() -> q.get(0) + "" + q + q.indexOf(1) + Arrays.toString(new int[] {1})
                + q.stream().collect(Collectors.groupingBy(x -> x % 2)));
    }

    public static String bundles() throws Exception {
        return both(() -> Locale.getDefault()
                + String.join(",", List.of("a"))
                + Currency.getInstance("EUR")
                + TimeZone.getTimeZone("UTC").getID()
                + new java.text.SimpleDateFormat("yyyy").format(new Date(0))
                + java.text.NumberFormat.getInstance(Locale.US).format(1.5));
    }

    public static String reflect() throws Exception {
        return both(() -> {
            var m = String.class.getMethod("length");
            return m.invoke("ab") + "" + P.class.getRecordComponents().length
                    + EverydayReading.class.getDeclaredMethods().length + java.lang.reflect.Array.getLength(new int[2]);
        });
    }

    public static String proxies() throws Exception {
        return both(() -> {
            Supplier<?> s = (Supplier<?>) java.lang.reflect.Proxy.newProxyInstance(
                    EverydayReading.class.getClassLoader(), new Class<?>[] {Supplier.class}, (p, m, a) -> 3);
            return s.get();
        });
    }

    public static String serial() throws Exception {
        var q = new ArrayList<>(List.of(1));
        return both(() -> {
            var b = new java.io.ByteArrayOutputStream();
            new java.io.ObjectOutputStream(b).writeObject(q);
            return new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(b.toByteArray())).readObject();
        });
    }
}
