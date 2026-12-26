/** One field stored through two references, and an object handed over before and after a store to its field. */
public class More {
    int x, y; static More s; static int sink;
    static void overOther(More p, More q) { p.x = 1; q.x = 2; p.x = 3; }
    static void publishThenStore(int k) { More o = new More(); s = o; o.x = k; }
    static void storeThenPublish(int k) { More o = new More(); o.x = k; s = o; }
    public static void main(String[] a) { int n = Integer.parseInt(a[0]);
        for (int i = 0; i < n; i++) { More o = new More(), p = (i & 1) == 0 ? o : new More(); overOther(o, p); publishThenStore(i); storeThenPublish(i); }
        System.out.println("ran"); }
}
