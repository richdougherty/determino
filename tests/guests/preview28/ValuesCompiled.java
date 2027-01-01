/** What compilers have their own code for with value classes: `==`, monitors, and constructors. In rounds, to compile between them. */
public class ValuesCompiled {
    static value record Point(int x, int y) {}
    static value class Named {
        final Object name;
        final long number;
        Named(Object name, long number) { this.name = name; this.number = number; super(); }
    }
    static class Box { int v; Object of; }
    static int locked;
    static Point given;
    static Object last;

    static int any(Object a, Object b) { return a == b ? 1 : 0; }
    static int points(Point a, Point b) { return a != b ? 1 : 0; }
    /** One of them can't be of a value class. */
    static int box(Box a, Object b) { int v = a.v; if (a == b) v += 10; return v + a.v; }
    static int within(Box a, Object b) { int v = a.v; if (a.of == b) v += 10; return v + a.v; }
    static int locks(Object o) { synchronized (o) { locked++; } return locked; }
    static int own(int x) { Box b = new Box(); synchronized (b) { b.v = x; } return b.v; }
    static int makes(int x) { Point a = new Point(x, 2), b = new Point(2, x); return a == b ? 1 : a.x() + b.x(); }
    static int keeps(int x) { given = new Point(x, x + 1); return given.x() + given.y(); }
    static int names(Object name, int n) { Named a = new Named(name, n), b = new Named(name, 5); last = a; return a == b ? 1 : 0; }
    static int numbers(int x, int y) { Integer a = x, b = y; return a == b ? 1 : 0; }
    static int loops(Point[] all, Object o) { int n = 0; for (Object p : all) if (p == o) n++; return n; }

    static int thrown(Object o) {
        try { return locks(o); } catch (IdentityException e) { return -1; }
    }

    public static void main(String[] args) {
        Box box = new Box(), other = new Box();
        Point[] all = { new Point(1, 2), new Point(2, 2), null, new Point(1, 2) };
        String text = new String("a");
        for (int round = 0; round < 2; round++) {
            box.v = 3;
            box.of = new Point(1, 2);
            locked = 0;
            System.out.println("any " + any(all[0], all[3]) + any(all[0], all[1]) + any(all[0], null) + any(null, null) + any(box, box)
                + any(box, other) + any(all[0], new Named(null, 1)) + any(text, "a") + any(1234, 1234) + any(1234, 1234L));
            System.out.println("points " + points(all[0], all[3]) + points(all[0], all[1]) + points(all[2], all[0]) + points(null, null));
            System.out.println("box " + box(box, box) + " " + box(box, other) + " " + box(box, all[0]) + " " + box(box, null));
            System.out.println("within " + within(box, all[0]) + " " + within(box, all[1]) + " " + within(box, box));
            System.out.println("locks " + thrown(box) + " " + thrown(all[0]) + " " + thrown(5) + " " + thrown(text) + " " + locked);
            System.out.println("own " + own(4));
            System.out.println("makes " + makes(2) + " " + makes(3));
            System.out.println("keeps " + keeps(7) + " " + given);
            System.out.println("names " + names(text, 5) + names(text, 6) + names(new Point(1, 1), 5) + " " + ((Named) last).number);
            System.out.println("numbers " + numbers(5000, 5000) + numbers(5, 6));
            System.out.println("loops " + loops(all, new Point(1, 2)) + loops(all, null));
        }
    }
}
