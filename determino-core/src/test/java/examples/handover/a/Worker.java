package examples.handover.a;

/** One of two classes of one simple name, the same layout, whose call hands over a different field ({@code SitesTest}). */
public class Worker {
    static Object x;
    static Object y;

    static void put(Object o) {}

    public static void run() {
        put(x);
    }
}
