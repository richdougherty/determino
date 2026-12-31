/** Each of two threads stores to its own field and loads the other's; with `own`, it loads its own one in between. */
public class OwnFirst {
    int x, y, a, b, own;

    void first(boolean own) {
        x = 1;
        if (own) { this.own += x; }
        a = y;
    }

    void second(boolean own) {
        y = 1;
        if (own) { this.own += y; }
        b = x;
    }

    public static void main(String[] args) throws Exception {
        boolean own = args.length > 0;
        OwnFirst o = new OwnFirst();
        Thread s = new Thread(() -> o.first(own)), t = new Thread(() -> o.second(own));
        s.start();
        t.start();
        s.join();
        t.join();
        System.out.println(o.a + " " + o.b);
    }
}
