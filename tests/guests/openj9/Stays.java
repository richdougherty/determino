// Objects that never leave their method, or do. Which of them keep their monitor in OpenJ9's compiled code is in tests/openj9.rs.
public class Stays {
    int n;
    Stays next;
    static Stays shared = new Stays();
    static Object last;
    static int s;

    // It makes an object, so that it isn't taken in unless a test says so.
    static void other(int x) { last = new int[x]; s += x; }
    static int fails(int x) { last = new int[x]; if (x > 0) throw new IllegalStateException("no"); return x; }
    static int in(int x) { return x * 3 + s; }

    static class Counter {
        int n;
        synchronized int add(int x) { return n += x; }
    }

    static int plain(int x) { Stays e = new Stays(); synchronized (e) { e.n = x; } return e.n; }
    static int call(int x) { Stays e = new Stays(); synchronized (e) { e.n = x; } other(x); return e.n; }
    static int callWithin(int x) { Stays e = new Stays(); synchronized (e) { e.n = x; other(x); } return e.n; }
    static int throwsWithin(int x) {
        Stays e = new Stays();
        try { synchronized (e) { e.n = x; synchronized (e) { return fails(x); } } }
        catch (IllegalStateException z) { return 1000 + e.n; }
    }
    static int takenInAfter(int x) { Stays e = new Stays(); synchronized (e) { e.n = x; } int k = in(x); return e.n + k; }
    static int takenInAfterCall(int x) { Stays e = new Stays(); other(x); int k = in(x); synchronized (e) { e.n = x; } return e.n + k; }
    static int takenInBefore(int x) { Stays e = new Stays(); int k = in(x); synchronized (e) { e.n = x; } return e.n + k; }
    static int takenInWithin(int x) { Stays e = new Stays(); synchronized (e) { e.n = in(x); } return e.n; }
    static int unusedAfter(int x) { Stays e = new Stays(); synchronized (e) { e.n = x; } int m = e.n; other(x); return m + in(x); }
    static int another(int x) { Stays a = new Stays(); synchronized (a) { a.n = x; } Stays b = new Stays(); b.n = x; return a.n + b.n; }
    static int stored(int x) { Stays a = new Stays(), b = new Stays(); a.next = b; synchronized (b) { b.n = x; } return a.n + b.n; }
    static int inEachTurn(int x) { int t = 0; for (int i = 0; i < x; i++) { Stays e = new Stays(); synchronized (e) { e.n = i; } t += e.n; } return t; }
    static int beforeLoop(int x) { Stays e = new Stays(); synchronized (e) { e.n = x; } int t = 0; for (int i = 0; i < x; i++) { t += i; } return t + e.n; }
    static int once(int x) { Counter c = new Counter(); return c.add(x); }
    static int twice(int x) { Counter c = new Counter(); c.add(x); c.add(2); return c.n; }
    static int notNeeded(int x) { Counter c = new Counter(); c.add(x); int m = c.n; other(x); return m + in(x); }
    static int nested(int x) { return takenInAfter(x); }
    static int given(Stays e, int x) { synchronized (e) { e.n = x; } int k = in(x); return e.n + k; }
    static int gives(int x) { return given(new Stays(), x); }
    static int array(int x) { int[] a = new int[2]; synchronized (a) { a[1] = x; } return a[1]; }
    static int arrayAt(int x) { int[] a = new int[2]; synchronized (a) { a[x & 1] = x; } return a[0] + a[1]; }
    static int arrayOfAny(int x) { int[] a = new int[x]; synchronized (a) { a[0] = x; } return a[0]; }
    static int arrayAfter(int x) { int[] a = new int[2]; synchronized (a) { a[0] = x; } return a[0] + in(x); }
    static int arrayInTurns(int x) { int t = 0; for (int i = 0; i < x; i++) { int[] a = new int[1]; synchronized (a) { a[0] = i; } t += a[0]; } return t; }
    static int arrayTooLong(int x) { int[] a = new int[700]; synchronized (a) { a[x] = x; } return a[x]; }
    static int leaves(int x) { Stays e = new Stays(); synchronized (e) { e.n = x; } shared = e; return e.n; }

    static void round(int x) {
        System.out.println(plain(x) + " " + call(x) + " " + callWithin(x) + " " + throwsWithin(x) + " " + takenInAfter(x)
            + " " + takenInAfterCall(x) + " " + takenInBefore(x) + " " + takenInWithin(x) + " " + unusedAfter(x)
            + " " + another(x) + " " + stored(x) + " " + inEachTurn(x) + " " + beforeLoop(x));
        System.out.println(once(x) + " " + twice(x) + " " + notNeeded(x) + " " + nested(x) + " " + gives(x) + " " + array(x)
            + " " + arrayAt(x) + " " + arrayOfAny(x) + " " + arrayAfter(x) + " " + arrayInTurns(x) + " " + arrayTooLong(x) + " " + leaves(x));
    }

    public static void main(String[] args) {
        int rounds = args.length > 0 ? Integer.parseInt(args[0]) : 2;
        for (int i = 0; i < rounds; i++) { s = 0; round(3); }
    }
}
