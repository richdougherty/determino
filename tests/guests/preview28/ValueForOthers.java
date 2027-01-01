/** One thread makes an object of a value class and stores it in a plain field, the other loads it from there. */
public class ValueForOthers {
    static value class Pair {
        final int a, b;
        Pair(int a, int b) { this.a = a; this.b = b; super(); }
    }
    static Pair pair;
    static int seen;

    static void makes() { pair = new Pair(1, 2); }
    static int looks() { Pair p = pair; return p == null ? 0 : p.a * 10 + p.b; }

    public static void main(String[] args) throws Exception {
        makes();
        looks();
        pair = null;
        Thread a = new Thread(ValueForOthers::makes), b = new Thread(() -> seen = looks());
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println(seen);
    }
}
