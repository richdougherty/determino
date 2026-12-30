import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** For expressions that somebody evaluates where a thread stands: fields, methods, and one that waits for another thread. */
public class Evaluates {
    static int calls;
    static final Object LOCK = new Object();
    static volatile boolean held;

    private int count = 7;
    long wide = 1L << 40;
    byte small = -3;
    char letter = 'q';
    float half = 0.5f;
    double third = 1.0 / 3;
    String name = "till";
    String none;
    int[] numbers = {3, 1, 4};
    Evaluates next;

    static class Special extends Evaluates {
        int own = 11;

        @Override
        String who() {
            return "special";
        }
    }

    class Inner {
        int depth = 2;

        void stands() {
            here(depth + count);
        }
    }

    String who() {
        return "plain";
    }

    int adds(int n) {
        calls++;
        count += n;
        return count;
    }

    static String which(Object o) {
        return "Object";
    }

    static String which(String s) {
        return "String";
    }

    static String which(long n) {
        return "long";
    }

    static String which(Integer n) {
        return "Integer";
    }

    static int fails(int n) {
        throw new IllegalStateException("no " + n);
    }

    static int locks() {
        synchronized (LOCK) {
            return 1;
        }
    }

    static void nothing() {}

    static void here(int n) {}

    void stands(int n, List<String> list, Map<String, Integer> map) {
        here(n);
    }

    public static void main(String[] args) throws Exception {
        Evaluates e = new Evaluates();
        e.next = new Special();
        List<String> list = new ArrayList<>(List.of("a", "bc"));
        Map<String, Integer> map = new TreeMap<>(Map.of("one", 1));
        e.next.adds(Integer.valueOf(1));
        String text = String.format("%s", e.third) + list + map;
        e.stands(5, list, map);
        e.new Inner().stands();
        Thread holds = new Thread(() -> {
            synchronized (LOCK) {
                held = true;
            }
        }, "holds");
        holds.start();
        holds.join();
        System.out.println(e.count + " " + calls);
    }
}
