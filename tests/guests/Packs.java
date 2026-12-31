import java.util.Arrays;

/** Loops over arrays, for the compiler: some that OpenJ9 makes vector instructions of, and some that it doesn't. */
public class Packs {
    int[] a, b, c;
    long[] l, m;
    short[] s, t;
    float[] f, g;
    double[] d, e;
    byte[] y, z;
    Object[] o, p;
    int sum;

    /** `apart`: 0 if two of a kind are one array, below 0 if the second is too short. */
    Packs(int n, int apart) {
        int k = apart < 0 ? n * 2 / 3 : n;
        a = new int[n]; b = apart == 0 ? a : new int[k]; c = new int[n];
        l = new long[n]; m = apart == 0 ? l : new long[k];
        s = new short[n]; t = apart == 0 ? s : new short[k];
        f = new float[n]; g = apart == 0 ? f : new float[k];
        d = new double[n]; e = apart == 0 ? d : new double[k];
        y = new byte[n]; z = apart == 0 ? y : new byte[k];
        o = new Object[n]; p = apart == 0 ? o : new Object[k];
        for (int i = 0; i < k; i++) {
            b[i] = i * i - 7; m[i] = i * 77L - 5; t[i] = (short) (i * 9001); g[i] = i / 4f; e[i] = i / 8.0; z[i] = (byte) (i * 31);
            p[i] = i % 3 == 0 ? null : "";
        }
    }

    int all() {
        int h = Arrays.hashCode(a) + 3 * Arrays.hashCode(b) + 5 * Arrays.hashCode(c) + 7 * Arrays.hashCode(l) + 11 * Arrays.hashCode(m);
        h += 13 * Arrays.hashCode(s) + 17 * Arrays.hashCode(f) + 19 * Arrays.hashCode(d) + 23 * Arrays.hashCode(y) + sum;
        for (Object x : o) { h = h * 31 + (x == null ? 1 : 2); }
        return h;
    }

    void addInt() { int[] a = this.a, b = this.b; for (int i = 0; i < a.length; i++) { a[i] = b[i] + 1; } }
    void addLong() { long[] a = l, b = m; for (int i = 0; i < a.length; i++) { a[i] = b[i] + 1; } }
    void timesLong() { long[] a = l, b = m; for (int i = 0; i < a.length; i++) { a[i] = b[i] * 3; } }
    void addFloat() { float[] a = f, b = g; for (int i = 0; i < a.length; i++) { a[i] = b[i] + 1; } }
    void addDouble() { double[] a = d, b = e; for (int i = 0; i < a.length; i++) { a[i] = b[i] * 2; } }
    void copyInt() { int[] a = this.a, b = this.b; for (int i = 0; i < a.length; i++) { a[i] = b[i]; } }
    void copyShort() { short[] a = s, b = t; for (int i = 0; i < a.length; i++) { a[i] = b[i]; } }
    void copyLong() { long[] a = l, b = m; for (int i = 0; i < a.length; i++) { a[i] = b[i]; } }
    void three() { int[] a = this.a, b = this.b, c = this.c; for (int i = 0; i < a.length; i++) { c[i] = a[i] + b[i]; } }
    void same() { int[] b = this.b; for (int i = 0; i < b.length; i++) { b[i] = b[i] * 3; } }
    void ahead() { int[] b = this.b; for (int i = 0; i < b.length - 1; i++) { b[i] = b[i + 1] + 1; } }
    void shifted() { int[] a = this.a, b = this.b; for (int i = 0; i < a.length - 1; i++) { a[i] = b[i + 1]; } }
    void two() { int[] a = this.a, b = this.b, c = this.c; for (int i = 0; i < a.length; i++) { a[i] = b[i] + 1; c[i] = b[i] + 2; } }
    void chain() { int[] a = this.a, b = this.b, c = this.c; for (int i = 0; i < a.length; i++) { a[i] = b[i] + 1; c[i] = a[i] + 2; } }
    void local() { int[] a = this.a, b = this.b; for (int i = 0; i < a.length; i++) { int x = b[i]; a[i] = x * x; } }
    void bits() { int[] a = this.a, b = this.b; for (int i = 0; i < a.length; i++) { a[i] = b[i] ^ 7; } }

    void addByte() { byte[] a = y, b = z; for (int i = 0; i < a.length; i++) { a[i] = (byte) (b[i] + 1); } }
    void sums() { int[] b = this.b; int n = 0; for (int i = 0; i < b.length; i++) { n += b[i]; b[i] = n; } }
    void back() { int[] b = this.b; for (int i = 1; i < b.length; i++) { b[i] = b[i - 1] + 1; } }
    void down() { int[] a = this.a, b = this.b; for (int i = a.length - 1; i >= 0; i--) { a[i] = b[i] + 1; } }
    void step() { int[] a = this.a, b = this.b; for (int i = 0; i < a.length; i += 2) { a[i] = b[i] + 1; } }
    void when() { int[] a = this.a, b = this.b; for (int i = 0; i < a.length; i++) { if (b[i] > 0) { a[i] = b[i]; } } }
    void objects() { Object[] a = o, b = p; for (int i = 0; i < a.length; i++) { a[i] = b[i]; } }
    void divide() { int[] a = this.a, b = this.b; for (int i = 0; i < a.length; i++) { a[i] = b[i] / 3; } }
    void index() { int[] a = this.a; for (int i = 0; i < a.length; i++) { a[i] = i; } }
    void fields() { for (int i = 0; i < a.length; i++) { a[i] = b[i] + 1; } }
    void mixed() { int[] a = this.a; long[] b = m; for (int i = 0; i < a.length; i++) { a[i] = a[i] + 1; b[i] = b[i] + 2; } }

    static void run(String name, int n, int apart, StringBuilder to) {
        Packs p = new Packs(n, apart);
        String end = "";
        try {
            switch (name) {
                case "addInt" -> p.addInt();
                case "addLong" -> p.addLong();
                case "timesLong" -> p.timesLong();
                case "addFloat" -> p.addFloat();
                case "addDouble" -> p.addDouble();
                case "copyInt" -> p.copyInt();
                case "copyShort" -> p.copyShort();
                case "copyLong" -> p.copyLong();
                case "three" -> p.three();
                case "same" -> p.same();
                case "ahead" -> p.ahead();
                case "shifted" -> p.shifted();
                case "two" -> p.two();
                case "chain" -> p.chain();
                case "local" -> p.local();
                case "bits" -> p.bits();
                case "addByte" -> p.addByte();
                case "sums" -> p.sums();
                case "back" -> p.back();
                case "down" -> p.down();
                case "step" -> p.step();
                case "when" -> p.when();
                case "objects" -> p.objects();
                case "divide" -> p.divide();
                case "index" -> p.index();
                case "fields" -> p.fields();
                default -> p.mixed();
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            end = "!";
        }
        to.append(' ').append(p.all()).append(end);
    }

    static final String[] ALL = {
        "addInt", "addLong", "timesLong", "addFloat", "addDouble", "copyInt", "copyShort", "copyLong", "three", "same", "ahead", "shifted",
        "two", "chain", "local", "bits", "addByte", "sums", "back", "down", "step", "when", "objects", "divide", "index", "fields", "mixed",
    };

    public static void main(String[] args) {
        for (int round = 0; round < 2; round++) {
            for (String name : ALL) {
                StringBuilder all = new StringBuilder(name);
                for (int apart = -1; apart < 2; apart++) {
                    run(name, 21, apart, all);
                }
                run(name, 0, 1, all);
                run(name, 8, 1, all);
                System.out.println(all);
            }
        }
    }
}
