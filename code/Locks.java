/** A lock taken in a loop, twice in a row, of an object nobody else has, and inside itself. */
public class Locks {
    int n, m;
    static void loop(Locks o, int k) { for (int i = 0; i < k; i++) { synchronized (o) { o.n++; } } }
    static void two(Locks o) { synchronized (o) { o.n++; } synchronized (o) { o.m++; } }
    static void twoWithStoreBetween(Locks o, Locks p) { synchronized (o) { o.n++; } p.m = 1; synchronized (o) { o.m++; } }
    static int fresh(int k) { Locks o = new Locks(); synchronized (o) { o.n = k; } return o.n; }
    synchronized void inc() { n++; }
    static void nested(Locks o) { synchronized (o) { o.inc(); } }
    public static void main(String[] a) { int k = Integer.parseInt(a[0]); int s = 0; Locks o = new Locks(), p = new Locks();
        for (int i = 0; i < k; i++) { loop(o, 7); two(o); twoWithStoreBetween(o, p); s += fresh(i); nested(o); }
        System.out.println(s + o.n); }
}
