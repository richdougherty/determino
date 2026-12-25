package examples.subset;

import java.io.*;
import java.lang.invoke.*;
import java.lang.reflect.*;
import java.math.*;
import java.nio.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.*;
import java.util.function.*;
import java.util.stream.*;
import java.util.zip.*;

/**
 * What a library does all day, on one thread: arrays, collections, streams, buffers, serialization, compression, text,
 * reflection, callbacks. Each program returns what a JVM's one right answer is made of.
 */
public class OneThread {
    /** The program that isn't the library: it calls one of the library's by its name. */
    public static class Program {
        public static String run(String library, String name) throws Exception {
            return (String) Class.forName(library).getMethod(name).invoke(null);
        }
    }

    int n;
    int[] a = new int[4];
    long wide;
    String text;
    OneThread next;
    static int count;
    static int[] table = {1, 2, 3};

    public static class Copy implements Cloneable, Serializable {
        int x;
        int[] in = new int[2];
        transient int t = 5;

        public Copy clone() {
            try {
                return (Copy) super.clone();
            } catch (CloneNotSupportedException e) {
                throw new Error(e);
            }
        }

        private void writeObject(ObjectOutputStream o) throws IOException {
            x++;
            o.defaultWriteObject();
            x++;
        }

        private void readObject(ObjectInputStream i) throws Exception {
            i.defaultReadObject();
            t = x * 2;
            in[1] = t;
        }
    }

    public static class Ext implements Externalizable {
        public int x;
        public int[] v = new int[3];

        public Ext() {}

        public void writeExternal(ObjectOutput o) throws IOException {
            v[2] = x;
            o.writeInt(x);
            o.writeObject(v);
        }

        public void readExternal(ObjectInput i) throws IOException, ClassNotFoundException {
            x = i.readInt();
            v = (int[]) i.readObject();
            v[0] = x + 1;
        }
    }

    public static class Buf extends ByteArrayOutputStream {
        void poke(int i, int b) {
            buf[i] = (byte) b;
        }

        int len() {
            return count;
        }
    }

    public static class In extends BufferedInputStream {
        In(InputStream i) {
            super(i, 4);
        }

        void poke() {
            buf[pos] = 'Z';
        }
    }

    public static class Own extends AbstractList<Integer> {
        Integer[] e = new Integer[2];
        int n;

        public Integer get(int i) {
            return e[i];
        }

        public int size() {
            return n;
        }

        public void add(int at, Integer v) {
            if (n == e.length) e = Arrays.copyOf(e, 2 * n);
            System.arraycopy(e, at, e, at + 1, n - at);
            e[at] = v;
            n++;
        }

        public Integer set(int i, Integer v) {
            Integer old = e[i];
            e[i] = v;
            return old;
        }
    }

    static Object round(Object o) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ObjectOutputStream x = new ObjectOutputStream(b)) {
            x.writeObject(o);
        }
        return new ObjectInputStream(new ByteArrayInputStream(b.toByteArray())).readObject();
    }

    public static String superClone() {
        Copy c = new Copy();
        c.x = 3;
        c.in[0] = 4;
        Copy d = c.clone();
        d.x++;
        c.x = 9;
        d.in[1] = 6;
        return c.x + " " + d.x + " " + c.in[1] + " " + d.in[0];
    }

    public static String clone2() {
        int[][] m = {{1, 2}, {3, 4}};
        m[0][1] = 5;
        int[][] k = m.clone();
        k[1] = new int[] {7};
        m[0][0] = 8;
        k[0][1]++;
        return Arrays.deepToString(m) + Arrays.deepToString(k);
    }

    public static String serialOwn() throws Exception {
        Copy c = new Copy();
        c.x = 3;
        c.in[0] = 4;
        Copy d = (Copy) round(c);
        d.x += 1;
        return c.x + " " + d.x + " " + d.t + " " + d.in[0] + " " + d.in[1];
    }

    public static String external() throws Exception {
        Ext e = new Ext();
        e.x = 4;
        Ext f = (Ext) round(e);
        f.v[1] = 2;
        return f.x + Arrays.toString(f.v) + Arrays.toString(e.v);
    }

    public static String protectedBuf() {
        Buf b = new Buf();
        b.write(1);
        b.write(2);
        b.poke(1, 9);
        b.write(new byte[40], 0, 40);
        b.poke(0, 8);
        b.write(3);
        byte[] r = b.toByteArray();
        return r[0] + " " + r[1] + " " + r[42] + " " + b.len();
    }

    public static String protectedIn() throws Exception {
        In i = new In(new ByteArrayInputStream("abcdefgh".getBytes()));
        int x = i.read();
        i.poke();
        return (char) x + "" + (char) i.read() + new String(i.readAllBytes());
    }

    public static String ownList() {
        Own o = new Own();
        for (int i = 0; i < 9; i++) o.add(i / 2, i);
        o.set(1, 70);
        Collections.sort(o);
        Collections.reverse(o);
        o.subList(0, 2).replaceAll(i -> i + 1);
        return o + " " + o.stream().mapToInt(i -> i).sum() + " " + o.contains(3);
    }

    public static String sortTo() {
        Integer[] e = {3, 1, 2, 5, 4};
        e[0] = 9;
        Arrays.sort(e, (x, y) -> y - x);
        e[4] = 7;
        int[] p = new int[60];
        for (int i = 0; i < 60; i++) p[i] = (i * 37) % 60;
        Arrays.sort(p, 5, 55);
        p[30]++;
        return Arrays.toString(e) + Arrays.toString(p);
    }

    public static String fills() {
        long[] l = new long[5];
        l[1] = 4;
        Arrays.setAll(l, i -> l[i] + i);
        l[3]++;
        Arrays.parallelPrefix(l, Long::sum);
        l[0] = 7;
        return Arrays.toString(l);
    }

    public static String zipped() throws Exception {
        byte[] in = new byte[300];
        for (int i = 0; i < 300; i++) in[i] = (byte) (i % 7);
        Deflater d = new Deflater();
        d.setInput(in);
        d.finish();
        byte[] out = new byte[200];
        int n = d.deflate(out);
        out[n] = 77;
        Inflater f = new Inflater();
        f.setInput(out, 0, n);
        byte[] back = new byte[301];
        int m = f.inflate(back);
        back[300] = 5;
        back[0] = 6;
        CRC32 c = new CRC32();
        c.update(back);
        return n + " " + m + " " + c.getValue() + " " + out[n];
    }

    public static String gzip() throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (OutputStream g = new GZIPOutputStream(b)) {
            byte[] x = "hello hello hello".getBytes();
            x[0] = 'J';
            g.write(x);
            x[1] = 'u';
            g.write(x);
        }
        byte[] r = new byte[40];
        int n = new GZIPInputStream(new ByteArrayInputStream(b.toByteArray())).readNBytes(r, 0, 40);
        r[2] = '_';
        return new String(r, 0, n);
    }

    public static String digest() throws Exception {
        byte[] x = new byte[100];
        x[5] = 3;
        MessageDigest m = MessageDigest.getInstance("SHA-256");
        m.update(x);
        x[5] = 4;
        m.update(x, 5, 3);
        byte[] r = m.digest();
        r[0] = 1;
        return HexFormat.of().formatHex(r);
    }

    public static String base64() {
        byte[] src = {1, 2, 3, 4, 5};
        src[2] = 9;
        byte[] dst = new byte[12];
        int n = Base64.getEncoder().encode(src, dst);
        dst[n] = '!';
        dst[0] = 'Q';
        return new String(dst, 0, n + 1, StandardCharsets.ISO_8859_1);
    }

    public static String heapBuffer() {
        byte[] b = new byte[16];
        ByteBuffer v = ByteBuffer.wrap(b);
        v.putInt(0x01020304);
        b[1] = 9;
        int x = v.getInt(0);
        v.putLong(4, 77L);
        b[11]++;
        v.order(ByteOrder.LITTLE_ENDIAN).putShort(12, (short) 5);
        b[13] = 1;
        return x + " " + v.getLong(4) + " " + v.getShort(12) + Arrays.toString(b);
    }

    public static String directBuffer() {
        ByteBuffer v = ByteBuffer.allocateDirect(16);
        v.putInt(0, 5);
        v.put(3, (byte) 6);
        byte[] b = new byte[4];
        v.get(0, b);
        b[0] = 1;
        v.put(4, b);
        v.put(5, (byte) 8);
        return v.getInt(0) + " " + v.getInt(4) + Arrays.toString(b);
    }

    public static String charsets() throws Exception {
        char[] c = "h\u00e9llo\u4e2d".toCharArray();
        c[2] = 'L';
        byte[] b = new String(c).getBytes("UTF-8");
        b[0] = 'H';
        ByteBuffer out = ByteBuffer.wrap(new byte[20]);
        StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(c), out, true);
        out.array()[1] = 'x';
        char[] d = new char[9];
        new InputStreamReader(new ByteArrayInputStream(b), "UTF-8").read(d);
        d[7] = '!';
        return new String(b, "UTF-8") + out.array()[1] + out.position() + new String(d).trim();
    }

    public static String scanned() {
        Scanner s = new Scanner("12 ab 3.5\nline two");
        return s.nextInt() + s.next() + s.nextDouble() + s.nextLine() + s.nextLine();
    }

    public static String formats() {
        Object[] v = {1, "b", 2.5};
        v[1] = "c";
        String r = String.format("%03d %s %.2f", v);
        v[0] = 2;
        return r + String.format("%s", v) + new java.text.DecimalFormat("#,##0.00").format(12345.678);
    }

    public static String regex() {
        StringBuilder b = new StringBuilder();
        var m = java.util.regex.Pattern.compile("(\\d+)([a-z])").matcher("1a22b333c");
        while (m.find()) {
            m.appendReplacement(b, m.group(2) + m.group(1).length());
        }
        return m.appendTail(b).toString() + "a,b,,c".split(",").length;
    }

    public static String maps() {
        Map<String, Integer> m = new HashMap<>(2);
        for (int i = 0; i < 200; i++) m.merge("k" + i % 50, i, Integer::sum);
        Iterator<Integer> it = m.values().iterator();
        while (it.hasNext()) if (it.next() % 3 == 0) it.remove();
        TreeMap<String, Integer> t = new TreeMap<>(m);
        t.pollFirstEntry();
        t.headMap("k3").clear();
        return t.size() + " " + t.hashCode() + m.size();
    }

    public static String identity() {
        Map<Object, Integer> m = new IdentityHashMap<>(2);
        Object[] k = new Object[50];
        for (int i = 0; i < 50; i++) {
            k[i] = new Object();
            m.put(k[i], i);
        }
        int s = 0;
        for (int i = 0; i < 50; i += 2) s += m.remove(k[i]);
        for (Object o : k) s += m.getOrDefault(o, 1000);
        return s + " " + m.size();
    }

    public static String others() {
        BitSet b = new BitSet();
        for (int i = 0; i < 300; i += 7) b.set(i);
        b.flip(3, 100);
        EnumMap<TimeUnit, Integer> e = new EnumMap<>(TimeUnit.class);
        e.put(TimeUnit.DAYS, 1);
        e.put(TimeUnit.HOURS, 2);
        LinkedHashMap<Integer, Integer> l = new LinkedHashMap<>(4, .7f, true) {
            protected boolean removeEldestEntry(Map.Entry<Integer, Integer> x) {
                return size() > 3;
            }
        };
        for (int i = 0; i < 9; i++) {
            l.put(i, i);
            l.get(i - 1);
        }
        return b.hashCode() + " " + b.cardinality() + e + l;
    }

    public static String concurrentMaps() {
        ConcurrentHashMap<Integer, Integer> m = new ConcurrentHashMap<>(2);
        int[] calls = new int[1];
        for (int i = 0; i < 100; i++)
            m.computeIfAbsent(i % 60, k -> {
                calls[0]++;
                return k * 2;
            });
        m.compute(3, (k, v) -> {
            calls[0] += 10;
            return v + 1;
        });
        ConcurrentSkipListMap<Integer, Integer> s = new ConcurrentSkipListMap<>(m);
        s.pollLastEntry();
        return calls[0] + " " + m.hashCode() + " " + s.lastKey() + s.size();
    }

    public static String callbacks() {
        OneThread d = new OneThread();
        List<Integer> l = new ArrayList<>(List.of(1, 2, 3));
        l.forEach(i -> {
            d.n += i;
            d.a[i] = d.n;
        });
        l.removeIf(i -> {
            d.n++;
            return i == d.a[1] + 1;
        });
        Optional.of(4).map(i -> d.a[0] = i).ifPresent(i -> d.n += d.a[0]);
        return d.n + Arrays.toString(d.a) + l;
    }

    public static String streams() {
        int[] seen = new int[1];
        List<String> r = IntStream.range(0, 20)
                .peek(i -> seen[0] += i)
                .filter(i -> i % 3 == 0)
                .mapToObj(i -> i + ":" + seen[0])
                .collect(Collectors.toList());
        int[] x = IntStream.of(4, 2, 9).sorted().toArray();
        x[0]++;
        return r
                + Arrays.toString(x)
                + Stream.of("a", "b", "a").collect(Collectors.groupingBy(s -> s, TreeMap::new, Collectors.counting()));
    }

    public static String toArrays() {
        String[] n = new String[3];
        List<String> l = new ArrayList<>(List.of("a", "b"));
        String[] r = l.toArray(n);
        r[1] = "z";
        Object[] o = new ArrayDeque<>(l).toArray();
        o[0] = "y";
        l.set(0, r[1]);
        return n[0] + n[1] + o[0] + o[1] + l;
    }

    public static String readLoop() throws Exception {
        byte[] b = new byte[5];
        InputStream i = new ByteArrayInputStream("abcdefghijklm".getBytes());
        StringBuilder s = new StringBuilder();
        int n;
        while ((n = i.read(b, 1, 4)) > 0) {
            b[0] = '<';
            b[n]++;
            s.append(new String(b, 0, n + 1));
        }
        return s.toString();
    }

    public static String dataStreams() throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        d.writeUTF("h\u00e9");
        d.writeLong(-5);
        d.writeDouble(2.5);
        byte[] r = b.toByteArray();
        r[1] = 3;
        DataInputStream i = new DataInputStream(new ByteArrayInputStream(r));
        return i.readUTF() + i.readLong() + i.readDouble();
    }

    public static String reflected() throws Exception {
        OneThread d = new OneThread();
        d.n = 3;
        Field f = OneThread.class.getDeclaredField("n");
        int x = f.getInt(d);
        f.setInt(d, 5);
        d.n++;
        Method m = OneThread.class.getDeclaredMethod("bump", int[].class);
        int[] a = {1};
        a[0] = 2;
        m.invoke(d, a);
        a[0]++;
        OneThread e = OneThread.class.getDeclaredConstructor().newInstance();
        e.a[1] = 4;
        Object arr = Array.newInstance(int.class, 3);
        ((int[]) arr)[1] = 6;
        Array.setInt(arr, 1, Array.getInt(arr, 1) + 1);
        ((int[]) arr)[2] = 8;
        return x + " " + d.n + " " + a[0] + " " + e.a[1] + Arrays.toString((int[]) arr);
    }

    void bump(int[] v) {
        n += 10;
        v[0] += 10;
    }

    public static String proxied() {
        int[] calls = new int[2];
        @SuppressWarnings("unchecked")
        Comparator<Integer> c = (Comparator<Integer>) Proxy.newProxyInstance(
                OneThread.class.getClassLoader(), new Class<?>[] {Comparator.class}, (p, m, v) -> {
                    calls[0]++;
                    calls[1] += (Integer) v[0];
                    return Integer.compare((Integer) v[1], (Integer) v[0]);
                });
        List<Integer> l = new ArrayList<>(List.of(2, 3, 1));
        l.sort(c);
        calls[0]++;
        return l + " " + (calls[0] > 2) + (calls[1] > 3);
    }

    public static String fieldsOf() {
        OneThread d = new OneThread();
        d.next = d;
        d.next.wide = 1L << 40;
        d.wide += 3;
        d.text = "a";
        d.next.text += "b";
        d.n = d.a[2] = 5;
        d.a[d.n - 4] += d.n;
        count = 3;
        count += table[1];
        table[1] = count;
        return d.wide + d.text + Arrays.toString(d.a) + count + table[1];
    }

    public static String updaters() {
        AtomicIntegerArray x = new AtomicIntegerArray(3);
        x.setPlain(0, 4);
        x.lazySet(1, 5);
        x.getAndAdd(0, 2);
        AtomicReference<String> r = new AtomicReference<>("a");
        r.setPlain("b");
        r.updateAndGet(s -> s + "c");
        LongAdder l = new LongAdder();
        l.add(5);
        l.increment();
        return x + r.get() + l.sumThenReset() + l;
    }

    public static String bigs() {
        BigInteger b = BigInteger.ONE;
        for (int i = 1; i < 60; i++) b = b.multiply(BigInteger.valueOf(i));
        byte[] x = b.toByteArray();
        x[0]++;
        return new BigInteger(x).mod(BigInteger.valueOf(1_000_003)) + " "
                + b.modPow(BigInteger.TWO, BigInteger.valueOf(1_000_003))
                + new BigDecimal("10").divide(new BigDecimal("3"), 30, RoundingMode.HALF_UP);
    }

    public static String texts() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            b.append(i).insert(0, (char) ('a' + i % 26));
            b.setCharAt(1, 'Q');
        }
        char[] c = new char[10];
        b.getChars(3, 13, c, 0);
        c[4] = '_';
        b.append(c, 2, 5).replace(1, 3, "RST").reverse();
        return b
                + new String(c)
                + "x".repeat(3)
                + String.join("-", List.of("p", "q"))
                + "a b".toUpperCase().strip()
                + new StringTokenizer("a b c").countTokens();
    }

    public static String locked() throws Exception {
        OneThread d = new OneThread();
        ReentrantLock l = new ReentrantLock();
        for (int i = 0; i < 3; i++) {
            synchronized (d) {
                d.n++;
            }
            l.lock();
            try {
                d.a[i] = d.n;
            } finally {
                l.unlock();
            }
        }
        return d.n + Arrays.toString(d.a);
    }

    static class Lazy {
        static int made = ++count;
        static final int[] T = new int[3];

        static {
            T[1] = made;
            count += 5;
        }
    }

    public static String inits() {
        count = 10;
        int x = Lazy.T[1];
        Lazy.T[1]++;
        return x + " " + count + " " + Lazy.T[1];
    }

    public static String threadLocals() {
        ThreadLocal<int[]> t = ThreadLocal.withInitial(() -> new int[] {++count});
        count = 0;
        t.get()[0]++;
        t.get()[0]++;
        return t.get()[0] + " " + count;
    }

    public static String files() throws Exception {
        Path p = Files.createTempFile("a", "b");
        byte[] b = {1, 2, 3};
        b[1] = 9;
        Files.write(p, b);
        b[1] = 4;
        byte[] r = Files.readAllBytes(p);
        r[0]++;
        try (RandomAccessFile f = new RandomAccessFile(p.toFile(), "rw")) {
            f.seek(1);
            f.write(b, 1, 1);
            f.seek(0);
            byte[] q = new byte[3];
            f.readFully(q);
            q[2]++;
            f.close(); // Windows deletes no open file.
            Files.delete(p);
            return Arrays.toString(r) + Arrays.toString(q);
        }
    }

    public static String huffman() {
        String s = "abracadabra alakazam";
        int[] f = new int[128];
        for (char c : s.toCharArray()) f[c]++;
        record N(int w, String t, N l, N r) {}
        PriorityQueue<N> q = new PriorityQueue<>(Comparator.comparingInt(N::w).thenComparing(N::t));
        for (int i = 0; i < 128; i++) if (f[i] > 0) q.add(new N(f[i], "" + (char) i, null, null));
        while (q.size() > 1) {
            N x = q.poll(), y = q.poll();
            q.add(new N(x.w + y.w, x.t + y.t, x, y));
        }
        StringBuilder b = new StringBuilder();
        String[] code = new String[128];
        Deque<Object[]> d = new ArrayDeque<>();
        d.push(new Object[] {q.poll(), ""});
        while (!d.isEmpty()) {
            Object[] o = d.pop();
            N x = (N) o[0];
            if (x.l == null) code[x.t.charAt(0)] = (String) o[1];
            else {
                d.push(new Object[] {x.l, o[1] + "0"});
                d.push(new Object[] {x.r, o[1] + "1"});
            }
        }
        for (char c : s.toCharArray()) b.append(code[c]);
        return b.toString();
    }

    public static String growing() {
        char[] b = new char[2];
        int n = 0;
        for (int i = 0; i < 100; i++) {
            if (n == b.length) {
                char[] m = new char[n * 2];
                System.arraycopy(b, 0, m, 0, n);
                b = m;
            }
            if (i % 5 == 4) {
                System.arraycopy(b, 1, b, 0, --n);
                b[n - 1]++;
            }
            b[n++] = (char) ('a' + i % 26);
        }
        return new String(b, 0, n);
    }

    public static String matrix() {
        double[][] m = new double[4][4];
        for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) m[i][j] = i * 4 + j + (i == j ? 9 : 0);
        double det = 1;
        for (int c = 0; c < 4; c++) {
            for (int r = c + 1; r < 4; r++) {
                double f = m[r][c] / m[c][c];
                for (int k = c; k < 4; k++) m[r][k] -= f * m[c][k];
            }
            det *= m[c][c];
        }
        return Math.round(det) + "";
    }

    // What the JVM says of a null, and of a handle called wrongly.

    private static Exception none() {
        return null;
    }

    public static String printsTheStackOfNull() {
        Exception e = null;
        try {
            e.printStackTrace();
            return "printed";
        } catch (NullPointerException npe) {
            return npe.getMessage();
        }
    }

    public static String printsTheStackOfACallsNull() {
        try {
            none().printStackTrace();
            return "printed";
        } catch (NullPointerException npe) {
            return npe.getMessage();
        }
    }

    private static String read(VarHandle handle, MethodType type, Object... coordinates) {
        Object[] args = new Object[coordinates.length + 1];
        args[0] = handle;
        System.arraycopy(coordinates, 0, args, 1, coordinates.length);
        try {
            return "" + MethodHandles.varHandleInvoker(VarHandle.AccessMode.GET, type).invokeWithArguments(args);
        } catch (Throwable t) {
            return t.getClass() + ": " + t.getMessage();
        }
    }

    public static String invokesAHandleWrongly() {
        VarHandle elements = MethodHandles.arrayElementVarHandle(long[].class);
        MethodType right = MethodType.methodType(long.class, long[].class, int.class);
        long[] array = {7};
        return read(elements, right, array, 0)
                + read(elements, MethodType.methodType(long.class, long[].class), (Object) array)
                + read(null, right, array, 0);
    }

    private record Held(Object of) {}

    private static class Listed extends AbstractList<Object> {
        final Object of;

        Listed(Object of) {
            this.of = of;
        }

        public Object get(int i) {
            return of;
        }

        public int size() {
            return 1;
        }
    }

    /** A view of an array is changed by a store to the array: so is its hash, however that is asked for. */
    public static String hashesAViewJustWritten() throws Throwable {
        Integer[] in = {1, 2};
        byte[] bytes = {1, 2};
        List<Integer> list = Arrays.asList(in);
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        Object asObject = list;
        ToIntFunction<Object> reference = Object::hashCode;
        IntSupplier bound = buffer::hashCode;
        MethodHandle handle = MethodHandles.lookup()
                .findVirtual(Object.class, "hashCode", MethodType.methodType(int.class));
        Method method = Object.class.getMethod("hashCode");
        Map<Object, String> map = new HashMap<>(Map.of(List.of(9, 2), "found"));
        List<Object> hashes = new ArrayList<>();
        in[0] = 3;
        hashes.add(list.hashCode());
        in[0] = 4;
        hashes.add(asObject.hashCode());
        in[0] = 5;
        hashes.add(Objects.hashCode(list));
        in[0] = 6;
        hashes.add(Objects.hash(list, 1));
        in[0] = 7;
        hashes.add(reference.applyAsInt(list));
        in[0] = 8;
        hashes.add(method.invoke(list));
        in[0] = 9;
        hashes.add(map.get(list));
        in[0] = 10;
        hashes.add((int) handle.invokeExact(asObject));
        in[0] = 11;
        hashes.add(new Held(list).hashCode());
        in[0] = 12;
        hashes.add(new Listed(list).hashCode());
        in[0] = 13;
        hashes.add(Collections.unmodifiableList(list).hashCode());
        in[0] = 14;
        hashes.add(Map.entry("k", list).hashCode());
        in[0] = 15;
        hashes.add(Optional.of(list).hashCode());
        in[0] = 16;
        hashes.add(list.subList(0, 1).hashCode());
        in[0] = 17;
        hashes.add(Arrays.hashCode(in) + Arrays.deepHashCode(new Object[] {in}));
        bytes[0] = 3;
        hashes.add(buffer.hashCode());
        bytes[0] = 4;
        hashes.add(bound.getAsInt());
        bytes[0] = 5;
        hashes.add(Stream.of(buffer).mapToInt(Object::hashCode).sum());
        bytes[0] = 6;
        hashes.add(new Held(buffer).hashCode());
        return hashes.toString();
    }

    private static class Zone extends SimpleTimeZone {
        int x;

        Zone() {
            super(0, "a zone");
        }
    }

    /** What the JDK is given just after a store, where it writes a file or fills an array, or keeps a copy. */
    public static String givesWhatWasJustWritten() throws Exception {
        List<Object> found = new ArrayList<>();
        Thread[] threads = {null, null};
        Thread other = new Thread(() -> {});
        threads[0] = other;
        Thread.currentThread().getThreadGroup().enumerate(threads);
        found.add(threads[0] == other);
        threads[0] = other;
        Thread.enumerate(threads);
        found.add(threads[0] == other);
        Path file = Files.createTempFile("written", ".txt");
        char[] chars = {'a'};
        CharBuffer text = CharBuffer.wrap(chars);
        chars[0] = 'b';
        Files.writeString(file, text);
        found.add(Files.readString(file));
        String[] lines = {"a"};
        List<String> list = Arrays.asList(lines);
        lines[0] = "b";
        Files.write(file, list);
        found.add(Files.readString(file).strip()); // Windows ends a line in another way than a run does.
        byte[] bytes = {'a'};
        InputStream in = new ByteArrayInputStream(bytes);
        bytes[0] = 'b';
        Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
        found.add(Files.readString(file));
        Files.delete(file);
        LinkOption[] options = new LinkOption[1];
        Path inTheJdk = FileSystems.getFileSystem(java.net.URI.create("jrt:/")).getPath("/modules");
        options[0] = LinkOption.NOFOLLOW_LINKS;
        found.add(Files.exists(inTheJdk, options));
        TimeZone before = TimeZone.getDefault();
        Zone zone = new Zone();
        zone.x = 1;
        TimeZone.setDefault(zone);
        found.add(((Zone) TimeZone.getDefault()).x);
        TimeZone.setDefault(before);
        return found.toString();
    }

    private static class Handler extends java.net.URLStreamHandler {
        @Override
        protected java.net.URLConnection openConnection(java.net.URL u) {
            return new java.net.URLConnection(u) {
                @Override
                public void connect() {}

                @Override
                public InputStream getInputStream() {
                    return new ByteArrayInputStream(("read by the program: " + url).getBytes());
                }
            };
        }

        @Override
        protected boolean equals(java.net.URL a, java.net.URL b) {
            return a.getHost().length() == b.getHost().length();
        }

        @Override
        protected int hashCode(java.net.URL u) {
            return u.getHost().length();
        }
    }

    /** URLs made with a handler of the program's, which opens and compares them. */
    @SuppressWarnings("deprecation")
    public static String usesItsOwnUrlHandler() throws Exception {
        Handler handler = new Handler();
        java.net.URL a = new java.net.URL(null, "mine://a/x", handler), b = new java.net.URL(null, "mine://b/y", handler);
        java.net.URL http = new java.net.URL(null, "http://abc.example/", handler);
        return a.equals(b) + " " + a.equals(http) + " " + a.hashCode() + " " + http.hashCode() + " "
                + new String(a.openStream().readAllBytes()) + " "
                + new String(http.openConnection().getInputStream().readAllBytes());
    }

    private static class Hook extends Thread {
        @Override
        public boolean equals(Object o) {
            return o instanceof Hook;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    /** Two hooks that are equal are two hooks: they are told apart by identity. */
    public static String addsHooksThatAreEqual() {
        Hook first = new Hook(), second = new Hook();
        Runtime runtime = Runtime.getRuntime();
        runtime.addShutdownHook(first);
        String none = "" + runtime.removeShutdownHook(second);
        runtime.addShutdownHook(second);
        return none + runtime.removeShutdownHook(second) + runtime.removeShutdownHook(second)
                + runtime.removeShutdownHook(first);
    }

    /** An attribute for a new file that no file has. */
    public static String makesAFileWithAttributes() throws Exception {
        FileAttribute<String> unknown = new FileAttribute<>() {
            @Override
            public String name() {
                return "a:thing";
            }

            @Override
            public String value() {
                return "";
            }
        };
        Path file = Files.createTempFile("a", ".b");
        Files.delete(file);
        try {
            Files.createFile(file, unknown);
            return "made";
        } catch (UnsupportedOperationException e) {
            return e.getMessage() + " " + Files.exists(file);
        }
    }
}
