import java.util.*;

/** The ends of the stack and of the heap on Android: how deep a call goes, and what the errors say. */
public class EndsOfRoom {
    static int depth;
    static void none() { depth++; none(); }
    static int some(int a, long b, Object c) { depth++; return some(a + 1, b, c) + a; }
    static void array(int a, int b, int c, int d, int e, int f, int g) { depth++; array(b, c, d, e, f, g, a); }
    static synchronized void sync() { depth++; sync(); }

    static String end(Throwable e) {
        StackTraceElement[] t = e.getStackTrace();
        return e + ", trace " + (t.length - depth) + " longer, " + t[0].getMethodName() + ", cause " + e.getCause() + ", suppressed " + e.getSuppressed().length;
    }

    /** To within a few, as the frames before it differ. */
    static String about(int n) { return (n + 100) / 200 * 200 + ""; }

    static void all(String who) {
        depth = 0; try { none(); } catch (StackOverflowError e) { System.out.println(who + " none " + about(depth) + " " + end(e)); }
        depth = 0; try { some(1, 2, ""); } catch (StackOverflowError e) { System.out.println(who + " some " + about(depth) + " " + end(e)); }
        depth = 0; try { array(1, 2, 3, 4, 5, 6, 7); } catch (StackOverflowError e) { System.out.println(who + " array " + about(depth) + " " + end(e)); }
        depth = 0; try { sync(); } catch (StackOverflowError e) { System.out.println(who + " sync " + about(depth) + " " + end(e)); }
        depth = 0;
    }

    static long mb(long n) { return n + (1 << 19) >> 20; }

    static void size(String n) {
        Runtime r = Runtime.getRuntime();
        System.out.println(n + ": total " + mb(r.totalMemory()) + " MB, free " + mb(r.freeMemory()) + ", at most " + mb(r.maxMemory()));
    }

    static void fails(String n, Runnable r) {
        try {
            r.run();
            System.out.println(n + " went");
        } catch (OutOfMemoryError e) {
            e.addSuppressed(new Error());
            String says = end(e).replaceAll("[0-9]{4,10} free bytes", "N free bytes").replaceAll("footprint [0-9]{1,8},", "footprint N,").replaceAll("[0-9]+[KM]B until", "N until");
            System.out.println(n + " " + says);
        }
    }

    static Object keep;

    public static void main(String[] args) throws Exception {
        all("main");
        for (int mb : new int[] {10, 50, 100}) {
            keep = new byte[mb << 20];
            System.gc();
            size("with " + mb);
        }
        keep = null;
        System.gc();
        size("empty");
        fails("300 MB", () -> keep = new byte[300 << 20]);
        fails("250 MB", () -> keep = new byte[250 << 20]);
        keep = null;
        fails("bytes", () -> keep = new byte[Integer.MAX_VALUE]);
        fails("longs", () -> keep = new long[Integer.MAX_VALUE]);
        fails("objects", () -> keep = new Object[1 << 30]);
        keep = null;
        fails("reflect", () -> java.lang.reflect.Array.newInstance(byte.class, 400 << 20));
        fails("many", () -> { List<Object> l = new ArrayList<>(); while (true) l.add(new int[1 << 18]); });
        System.gc();
        size("after all that");
    }
}
