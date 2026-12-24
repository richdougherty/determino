package examples.jdk;

import java.io.*;
import java.lang.annotation.Retention;
import java.lang.reflect.*;
import java.math.*;
import java.nio.*;
import java.nio.charset.*;
import java.text.*;
import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import java.util.regex.*;
import java.util.stream.*;
import java.util.zip.*;

/**
 * What many of the JDK's areas give, each on one thread and as text, much of it through arrays that the program fills or
 * reads: a run is to give what the JVM does.
 */
public final class JdkTour {
    private JdkTour() {}

    static String hex(byte[] b) {
        return HexFormat.of().formatHex(b);
    }

    static byte[] bytes(int n) {
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) b[i] = (byte) (i * 31 + i / 7);
        return b;
    }

    public static String digests() throws Exception {
        StringBuilder s = new StringBuilder();
        for (String a : List.of("MD5", "SHA-1", "SHA-256", "SHA-512", "SHA3-256")) {
            var d = java.security.MessageDigest.getInstance(a);
            byte[] in = bytes(300);
            d.update(in, 0, 100);
            in[5] = 9;
            d.update(in, 100, 200);
            s.append(hex(d.digest()));
        }
        return s.toString();
    }

    public static String mac() throws Exception {
        var m = javax.crypto.Mac.getInstance("HmacSHA256");
        byte[] k = new byte[16];
        for (int i = 0; i < 16; i++) k[i] = (byte) i;
        m.init(new javax.crypto.spec.SecretKeySpec(k, "x"));
        return hex(m.doFinal(bytes(77)));
    }

    public static String aes() throws Exception {
        var c = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding");
        byte[] k = new byte[16], iv = new byte[16];
        for (int i = 0; i < 16; i++) {
            k[i] = (byte) i;
            iv[i] = (byte) (i * 3);
        }
        c.init(1, new javax.crypto.spec.SecretKeySpec(k, "AES"), new javax.crypto.spec.IvParameterSpec(iv));
        byte[] out = c.doFinal(bytes(100));
        c.init(2, new javax.crypto.spec.SecretKeySpec(k, "AES"), new javax.crypto.spec.IvParameterSpec(iv));
        return hex(out) + hex(c.doFinal(out));
    }

    public static String gcm() throws Exception {
        var c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        byte[] k = new byte[16], iv = new byte[12];
        for (int i = 0; i < 12; i++) {
            k[i] = (byte) i;
            iv[i] = (byte) (i * 3);
        }
        c.init(1, new javax.crypto.spec.SecretKeySpec(k, "AES"), new javax.crypto.spec.GCMParameterSpec(128, iv));
        c.updateAAD(iv);
        byte[] buf = new byte[200];
        byte[] in = bytes(50);
        int n = c.update(in, 0, 50, buf, 0);
        n += c.doFinal(buf, n);
        return n + hex(buf);
    }

    public static String zip() throws Exception {
        var o = new ByteArrayOutputStream();
        try (var z = new ZipOutputStream(o)) {
            for (int i = 0; i < 3; i++) {
                var e = new ZipEntry("a" + i);
                e.setTime(0);
                z.putNextEntry(e);
                z.write(bytes(500 + i));
                z.closeEntry();
            }
        }
        StringBuilder s = new StringBuilder();
        try (var z = new ZipInputStream(new ByteArrayInputStream(o.toByteArray()))) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) s.append(e.getName()).append(Arrays.hashCode(z.readAllBytes()));
        }
        var crc = new CRC32();
        byte[] b = bytes(9);
        b[3] = 7;
        crc.update(b);
        return s + " " + crc.getValue();
    }

    public static String gzip() throws Exception {
        var o = new ByteArrayOutputStream();
        try (var g = new GZIPOutputStream(o)) {
            byte[] b = new byte[10];
            for (int i = 0; i < 50; i++) {
                b[i % 10] = (byte) i;
                g.write(b);
            }
        }
        return hex(new GZIPInputStream(new ByteArrayInputStream(o.toByteArray())).readAllBytes());
    }

    record P(int x, String y, int[] z) {}

    record Q(P p, List<Object> l) {}

    static class S1 implements Serializable {
        int[] a = new int[3];
        String s;
        Map<String, int[]> m = new HashMap<>();
        transient int t = 5;

        private void writeObject(ObjectOutputStream o) throws IOException {
            a[1] = 8;
            o.defaultWriteObject();
            o.writeInt(t);
        }

        private void readObject(ObjectInputStream i) throws IOException, ClassNotFoundException {
            i.defaultReadObject();
            t = i.readInt() + 1;
            a[2] = t;
        }
    }

    static class Ex implements Externalizable {
        byte[] b = new byte[4];

        public Ex() {}

        public void writeExternal(ObjectOutput o) throws IOException {
            b[0] = 3;
            b[3] = 4;
            o.write(b);
        }

        public void readExternal(ObjectInput i) throws IOException {
            i.readFully(b);
            b[1] = 9;
        }
    }

    public static String serial() throws Exception {
        S1 v = new S1();
        v.a[0] = 4;
        v.s = "q";
        int[] w = new int[2];
        w[1] = 6;
        v.m.put("k", w);
        var o = new ByteArrayOutputStream();
        try (var x = new ObjectOutputStream(o)) {
            x.writeObject(v);
            x.writeObject(new Ex());
            x.writeObject(new ArrayList<>(List.of(1, "b")));
            Object[] arr = new Object[2];
            arr[0] = "z";
            x.writeObject(arr);
        }
        try (var i = new ObjectInputStream(new ByteArrayInputStream(o.toByteArray()))) {
            S1 r = (S1) i.readObject();
            return Arrays.toString(r.a)
                    + r.s
                    + Arrays.toString(r.m.get("k"))
                    + r.t
                    + hex(((Ex) i.readObject()).b)
                    + i.readObject()
                    + Arrays.toString((Object[]) i.readObject());
        }
    }

    public static String records() {
        int[] z = new int[2];
        z[0] = 1;
        P p = new P(3, "a", z);
        P q = new P(3, "a", z);
        return p.equals(q) + " " + new Q(p, null).equals(new Q(q, null)) + (p.hashCode() == q.hashCode());
    }

    public static String sorts() {
        StringBuilder s = new StringBuilder();
        Integer[] a = new Integer[100];
        int x = 7;
        for (int i = 0; i < 100; i++) {
            x = x * 1103515245 + 12345;
            a[i] = (x >>> 16) % 1000;
        }
        Integer[] b = a.clone();
        Arrays.sort(b);
        s.append(Arrays.toString(b));
        b = a.clone();
        Arrays.sort(b, Comparator.reverseOrder());
        s.append(Arrays.toString(b));
        int[] c = new int[50];
        for (int i = 0; i < 50; i++) c[i] = a[i];
        Arrays.sort(c);
        s.append(Arrays.toString(c)).append(Arrays.binarySearch(c, c[20]) >= 0);
        List<Integer> l = new ArrayList<>(Arrays.asList(a));
        Collections.sort(l);
        l.subList(3, 9).clear();
        s.append(l);
        String[] w = {"c", "b", "a"};
        w[0] = "d";
        Arrays.sort(w);
        s.append(String.join("", w));
        Arrays.setAll(c, i -> i == 0 ? 1 : c[i - 1] + 1);
        s.append(c[49]);
        return s.toString();
    }

    public static String streams() {
        int[] a = new int[20];
        for (int i = 0; i < 20; i++) a[i] = i * i % 7;
        StringBuilder s = new StringBuilder();
        s.append(Arrays.stream(a).filter(v -> v > 1).sorted().distinct().boxed().toList());
        TreeMap<Integer, Integer> gr = IntStream.range(0, 30)
                .boxed()
                .collect(Collectors.groupingBy(i -> i % 3, TreeMap::new, Collectors.summingInt(i -> a[i % 20])));
        s.append(gr);
        s.append(Stream.of("b", "a", "c").sorted(Comparator.reverseOrder()).collect(Collectors.joining(",")));
        s.append(Stream.iterate(1, i -> i * 2).limit(10).reduce(0, Integer::sum));
        s.append(Arrays.toString(Stream.of(1, 2, 3)
                .map(i -> {
                    int[] r = new int[1];
                    r[0] = i;
                    return r;
                })
                .flatMapToInt(Arrays::stream)
                .toArray()));
        s.append(Stream.of("x", "y")
                .collect(() -> new String[2], (r, v) -> r[v.equals("x") ? 0 : 1] = v, (p, q) -> {})[1]);
        s.append(IntStream.range(0, 100).map(i -> a[i % 20]).sum());
        double[] ds = DoubleStream.of(1, 2, 3).map(d -> d / 3).toArray();
        s.append(ds[2]);
        s.append(Stream.of(1, 2, 3, 4)
                .mapMulti((Integer i, Consumer<Object> c) -> {
                    Object[] o = new Object[1];
                    o[0] = i;
                    c.accept(o[0]);
                })
                .toList());
        return s.toString();
    }

    public static String collections() {
        StringBuilder s = new StringBuilder();
        s.append(new TreeMap<>(Map.of("a", 1, "b", 2)));
        var pq = new PriorityQueue<int[]>((p, q) -> p[0] - q[0]);
        for (int i = 0; i < 9; i++) {
            int[] e = new int[1];
            e[0] = (i * 5) % 9;
            pq.add(e);
        }
        while (!pq.isEmpty()) s.append(pq.poll()[0]);
        var e = new EnumMap<DayOfWeek, String>(DayOfWeek.class);
        e.put(DayOfWeek.FRIDAY, "f");
        s.append(e);
        var b = new BitSet();
        b.set(3);
        b.set(70);
        s.append(b).append(b.cardinality());
        s.append(new ArrayDeque<>(List.of(1, 2, 3)).pollLast());
        String[] t = new String[1];
        t[0] = "w";
        s.append(Arrays.asList(t)).append(List.of(t)).append(Set.of(t)).append(Collections.nCopies(2, t[0]));
        var lh = new LinkedHashMap<Integer, Integer>(16, .75f, true) {
            protected boolean removeEldestEntry(Map.Entry<Integer, Integer> x) {
                return size() > 3;
            }
        };
        for (int i = 0; i < 6; i++) {
            lh.put(i, i);
            lh.get(3);
        }
        s.append(lh);
        Object[] in = new Object[3];
        in[1] = "m";
        s.append(Arrays.asList(in).indexOf("m"));
        String[] tt = new ArrayList<>(List.of("g", "h")).toArray(new String[0]);
        s.append(tt[1]);
        String[] u = new String[4];
        u[3] = "old";
        u[2] = "x";
        new ArrayList<>(List.of("g", "h")).toArray(u);
        s.append(Arrays.toString(u));
        return s.toString();
    }

    public static String text() throws Exception {
        StringBuilder s = new StringBuilder();
        s.append(String.format(
                Locale.ROOT, "%05d|%-6s|%.3f|%x|%,d|%s", 42, "ab", Math.PI, 255, 1234567, Arrays.asList(1, 2)));
        char[] c = new char[5];
        for (int i = 0; i < 5; i++) c[i] = (char) ('a' + i);
        s.append(new String(c))
                .append(String.valueOf(c, 1, 2))
                .append(new StringBuilder().append(c).insert(2, c).reverse());
        "hello".getChars(1, 4, c, 0);
        s.append(c);
        s.append(new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.ROOT)).format(12345.678));
        s.append(MessageFormat.format("{0} is {1}", "a", "b"));
        byte[] b = "h\u00e9\u20ac\ud83d\ude00".getBytes("UTF-8");
        b[0] = 'H';
        s.append(new String(b, "UTF-8")).append(new String(b, 0, 3, "ISO-8859-1"));
        s.append(new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date(0)));
        s.append(new StringTokenizer("a b c").countTokens());
        s.append("a1b22".replaceAll("[0-9]+", "#")).append("%d %s".formatted(1, "x"));
        int[] cps = new int[2];
        cps[0] = 65;
        cps[1] = 0x1F600;
        s.append(new String(cps, 0, 2));
        return s.toString();
    }

    public static String regex() {
        StringBuilder s = new StringBuilder();
        Matcher m = Pattern.compile("(\\w+)@(\\w+)\\.com").matcher("a@b.com, cc@dd.com");
        while (m.find()) s.append(m.group(1)).append(m.start(2));
        s.append(Pattern.compile("x").matcher("axbx").replaceAll(r -> {
            char[] c = new char[2];
            c[0] = 'q';
            c[1] = (char) ('0' + r.start());
            return new String(c);
        }));
        s.append(Arrays.toString("a,b,,c".split(",")));
        return s.toString();
    }

    public static String big() {
        StringBuilder s = new StringBuilder();
        byte[] b = new byte[40];
        for (int i = 0; i < 40; i++) b[i] = (byte) (i * 7 + 1);
        BigInteger x = new BigInteger(b);
        s.append(x.pow(3).mod(BigInteger.valueOf(1000003))).append(x.modPow(x, x.add(BigInteger.TWO)));
        s.append(hex(x.toByteArray()));
        s.append(new BigDecimal("1.23456789").setScale(3, RoundingMode.HALF_UP))
                .append(new BigDecimal("10").divide(new BigDecimal("3"), 20, RoundingMode.DOWN));
        return s.toString();
    }

    public static String nio() throws Exception {
        StringBuilder s = new StringBuilder();
        ByteBuffer h = ByteBuffer.allocate(64);
        h.putInt(5).putLong(77L).put((byte) 1).putDouble(1.5);
        h.array()[2] = 9;
        h.flip();
        s.append(h.getInt()).append(h.getLong()).append(h.get()).append(h.getDouble());
        byte[] w = new byte[16];
        ByteBuffer v = ByteBuffer.wrap(w, 4, 8).slice();
        w[4] = 1;
        w[7] = 2;
        s.append(v.getInt());
        v.putInt(0x01020304);
        s.append(hex(w));
        ByteBuffer d = ByteBuffer.allocateDirect(32);
        d.put(w).flip();
        byte[] r = new byte[16];
        r[0] = 5;
        d.get(r, 2, 10);
        s.append(hex(r));
        IntBuffer ib = IntBuffer.wrap(new int[] {1, 2, 3});
        ib.array()[1] = 7;
        s.append(ib.get(1));
        CharBuffer cb = Charset.forName("UTF-16LE").decode(ByteBuffer.wrap(new byte[] {65, 0, 66, 0}));
        s.append(cb);
        CharsetEncoder e = StandardCharsets.UTF_8.newEncoder();
        char[] cc = new char[3];
        cc[0] = 'z';
        cc[1] = '\u20ac';
        cc[2] = 'y';
        ByteBuffer out = ByteBuffer.allocate(10);
        e.encode(CharBuffer.wrap(cc), out, true);
        s.append(hex(out.array()));
        s.append(h.compareTo(d)).append(h.duplicate().equals(h));
        return s.toString();
    }

    public static String io() throws Exception {
        StringBuilder s = new StringBuilder();
        var o = new ByteArrayOutputStream();
        var d = new DataOutputStream(new BufferedOutputStream(o, 7));
        d.writeUTF("h\u00e9");
        d.writeInt(3);
        byte[] b = new byte[20];
        for (int i = 0; i < 20; i++) b[i] = (byte) i;
        d.write(b, 3, 12);
        b[4] = 99;
        d.write(b);
        d.flush();
        var in = new DataInputStream(
                new PushbackInputStream(new BufferedInputStream(new ByteArrayInputStream(o.toByteArray()), 5), 3));
        s.append(in.readUTF()).append(in.readInt());
        byte[] r = new byte[30];
        r[29] = 1;
        in.readFully(r, 1, 12);
        s.append(hex(r)).append(in.available());
        var sw = new StringWriter();
        var pw = new PrintWriter(new BufferedWriter(sw, 4));
        char[] c = new char[9];
        Arrays.fill(c, 'k');
        c[8] = 'l';
        pw.write(c);
        pw.printf("%d%n", 5);
        pw.flush();
        s.append(sw.toString().trim());
        var br = new BufferedReader(new CharArrayReader(c), 3);
        s.append(br.readLine());
        var sc = new Scanner("1 2.5 abc\nxx");
        sc.useLocale(Locale.ROOT);
        s.append(sc.nextInt())
                .append(sc.nextDouble())
                .append(sc.next())
                .append(sc.nextLine())
                .append(sc.nextLine());
        s.append(new String(
                        new SequenceInputStream(new ByteArrayInputStream(b, 0, 2), new ByteArrayInputStream(b, 5, 2))
                                .readAllBytes(),
                        "ISO-8859-1")
                .length());
        s.append(new String(
                new FilterInputStream(new ByteArrayInputStream(c.length > 3 ? "own".getBytes() : null)) {
                    public int read(byte[] x, int off, int l) throws IOException {
                        int n = super.read(x, off, l);
                        for (int i = 0; i < n; i++) x[off + i]++;
                        return n;
                    }
                }.readAllBytes()));
        return s.toString();
    }

    interface Shape {
        default int area() {
            return 1;
        }

        int[] dims(int[] x);
    }

    @Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    @interface A {
        int[] v() default {1, 2};

        String n() default "d";
    }

    @A(v = 5)
    static class R {
        public int f = 3;
        private int[] g = {1};

        public int[] call(int[] a, String... s) {
            a[0]++;
            g[0] = a[0] + s.length;
            return g;
        }

        public static Object st(Object[] o) {
            o[0] = "set";
            return o;
        }
    }

    public static String reflect() throws Throwable {
        StringBuilder s = new StringBuilder();
        R r = new R();
        Method m = R.class.getMethod("call", int[].class, String[].class);
        int[] a = new int[1];
        a[0] = 4;
        String[] v = new String[2];
        v[1] = "x";
        int[] got = (int[]) m.invoke(r, a, v);
        s.append(got[0]).append(a[0]);
        Field f = R.class.getField("f");
        f.setInt(r, 9);
        s.append(r.f).append(f.get(r));
        Object arr = Array.newInstance(int.class, 3);
        Array.setInt(arr, 1, 6);
        ((int[]) arr)[2] = 7;
        s.append(Array.getInt(arr, 2)).append(((int[]) arr)[1]).append(Array.getLength(arr));
        Object[] o = new Object[1];
        s.append(((Object[]) R.class.getMethod("st", Object[].class).invoke(null, (Object) o))[0])
                .append(o[0]);
        s.append(Arrays.toString(R.class.getAnnotation(A.class).v()))
                .append(R.class.getAnnotation(A.class).n());
        Shape p = (Shape)
                Proxy.newProxyInstance(JdkTour.class.getClassLoader(), new Class<?>[] {Shape.class}, (x, mm, args) -> {
                    if (mm.isDefault()) return InvocationHandler.invokeDefault(x, mm, args);
                    int[] in = (int[]) args[0];
                    int[] out = new int[1];
                    out[0] = in[0] * 2;
                    in[0] = 0;
                    return out;
                });
        int[] q = new int[1];
        q[0] = 21;
        s.append(p.dims(q)[0]).append(q[0]).append(p.area());
        var mh = java.lang.invoke.MethodHandles.lookup()
                .findVirtual(
                        R.class,
                        "call",
                        java.lang.invoke.MethodType.methodType(int[].class, int[].class, String[].class));
        a[0] = 50;
        s.append(((int[]) mh.invoke(r, a, "p", "q", "r"))[0]);
        var sp = java.lang.invoke.MethodHandles.lookup()
                .findStatic(JdkTour.class, "sum", java.lang.invoke.MethodType.methodType(int.class, int[].class))
                .asCollector(int[].class, 3);
        s.append((int) sp.invoke(1, 2, 3));
        int[] sx = new int[3];
        sx[1] = 5;
        s.append((int) sp.asSpreader(int[].class, 3).invoke(sx));
        s.append(Arrays.toString(P.class.getRecordComponents()).length());
        return s.toString();
    }

    public static int sum(int[] a) {
        int s = 0;
        for (int x : a) s += x;
        return s;
    }

    public static String time() {
        return LocalDate.of(2024, 2, 29).plusYears(1)
                + ZonedDateTime.of(2024, 3, 31, 1, 30, 0, 0, ZoneId.of("Europe/Paris"))
                        .plusHours(1)
                        .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                + Duration.parse("PT1H2M").toMinutes()
                + DateTimeFormatter.ofPattern("EEE d MMM uuuu", Locale.ENGLISH).format(LocalDate.of(2020, 5, 6))
                + Period.between(LocalDate.of(2000, 1, 1), LocalDate.of(2020, 5, 6));
    }

    public static String xml() throws Exception {
        var d = javax.xml.parsers.DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(new ByteArrayInputStream("<a x='1'><b>t</b><b/></a>".getBytes()));
        var w = new StringWriter();
        var t = javax.xml.transform.TransformerFactory.newInstance().newTransformer();
        t.setOutputProperty("omit-xml-declaration", "yes");
        t.transform(new javax.xml.transform.dom.DOMSource(d), new javax.xml.transform.stream.StreamResult(w));
        return d.getElementsByTagName("b").getLength()
                + w.toString()
                + javax.xml.xpath.XPathFactory.newInstance().newXPath().evaluate("/a/@x", d);
    }

    public static String random() {
        Random r = new Random(5);
        byte[] b = new byte[9];
        r.nextBytes(b);
        return r.nextInt()
                + hex(b)
                + r.nextGaussian()
                + new SplittableRandom(3).nextInt(100)
                + r.ints(3, 0, 9).boxed().toList();
    }

    public static String misc() throws Exception {
        StringBuilder s = new StringBuilder();
        byte[] b = bytes(20);
        s.append(Base64.getEncoder().encodeToString(b))
                .append(hex(Base64.getMimeDecoder().decode("AAEC\r\nAw==")));
        byte[] dst = new byte[40];
        dst[39] = 7;
        s.append(Base64.getUrlEncoder().encode(b, dst)).append(hex(dst));
        s.append(UUID.nameUUIDFromBytes(b));
        var p = new Properties();
        p.load(new StringReader("a=1\nb : 2\n"));
        s.append(new TreeMap<>(p));
        s.append(Objects.hash(1, "a", null))
                .append(Arrays.deepToString(new int[][] {{1}, {2, 3}}))
                .append(Arrays.deepHashCode(new Object[] {b, "x"}));
        s.append(Arrays.equals(b, b.clone()))
                .append(Arrays.mismatch(b, new byte[20]))
                .append(Arrays.compare(new int[] {1, 2}, new int[] {1, 3}));
        long[] ls = new long[4];
        Arrays.fill(ls, 1, 3, 9);
        ls[0] = 4;
        s.append(Arrays.toString(ls)).append(Arrays.toString(Arrays.copyOfRange(ls, 0, 6)));
        s.append(java.net.URI.create("http://a/b?c=d").getQuery())
                .append(java.net.URLEncoder.encode("a b&\u00e9", "UTF-8"))
                .append(java.net.URLDecoder.decode("a+b%26", "UTF-8"));
        s.append(new StringJoiner("-", "<", ">").add("a").add("b"));
        var l = new AtomicIntegerArray(new int[] {1, 2});
        l.accumulateAndGet(1, 5, Integer::sum);
        s.append(l);
        char[] pw = new char[3];
        pw[0] = 'a';
        pw[1] = 'b';
        pw[2] = 'c';
        s.append(hex(javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(new javax.crypto.spec.PBEKeySpec(pw, b, 10, 128))
                .getEncoded()));
        return s.toString();
    }
}
