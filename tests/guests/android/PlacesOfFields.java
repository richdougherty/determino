import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;

/** Where fields are in their objects, and static ones in the object of their class. */
public class PlacesOfFields {
    interface Named { String NAME = "n" + 1; Object O = new Object(); default String name() { return NAME; } }
    interface Two extends Named { long L = Long.getLong("no", 5); String other(); }
    static abstract class Above implements Two {
        static byte b = 1; static long l = 2; static Object o = "o"; static boolean z; static double d; static float f; static char c; static short s; static int i;
        byte mb; long ml; Object mo; boolean mz; double md; float mf; char mc; short ms; int mi;
        final void fixed() { }
        void open() { }
        public final String other() { return "x"; }
    }
    static class Below extends Above {
        static int n; static String t;
        boolean last;
        @Override void open() { }
        public final int hashCode() { return 1; }
        final int more() { return 2; }
        private void mine() { }
        static void none() { }
    }
    static class Implements implements Two, Runnable, Comparable<Implements> {
        static int n;
        public String other() { return ""; }
        public void run() { }
        public int compareTo(Implements o) { return 0; }
    }
    static class Again extends Implements implements Callable<String> {
        static int n;
        @Override public final void run() { }
        public String call() { return ""; }
        public String name() { return ""; }
    }
    enum Plain { A, B }
    enum WithBodies { A { int x() { return 1; } }; abstract int x(); }
    record Point(int x, long y, String z) { static int n; }
    static final class Empty { static int n; }

    public static void main(String[] args) throws Exception {
        Method offset = Field.class.getDeclaredMethod("getOffset");
        Class<?>[] all = {
            Named.class, Two.class, Above.class, Below.class, Implements.class, Again.class, Plain.class, WithBodies.class,
            WithBodies.A.getClass(), Point.class, Empty.class, Integer.class, Long.class, ForkJoinPool.class, ArrayList.class,
            Random.class, HashMap.class, ConcurrentHashMap.class, TimeUnit.class, Enum.class, Number.class, AbstractMap.class,
            ThreadLocalRandom.class, Exchanger.class, CompletableFuture.class, Math.class, Collections.class, Locale.class,
        };
        for (Class<?> c : all) {
            Field[] fields = c.getDeclaredFields();
            Arrays.sort(fields, Comparator.comparing(Field::getName));
            StringBuilder s = new StringBuilder(c.getName() + ":");
            for (Field f : fields) {
                s.append(Modifier.isStatic(f.getModifiers()) ? " static " : " ").append(f.getName()).append(' ').append(offset.invoke(f));
            }
            System.out.println(s);
        }
        ForkJoinPool pool = new ForkJoinPool(2);
        System.out.println(pool.invoke(new RecursiveTask<Integer>() {
            protected Integer compute() {
                ForkJoinTask<Integer> other = ForkJoinTask.adapt(() -> 40).fork();
                return 2 + other.join();
            }
        }));
        pool.shutdown();
        System.out.println(pool.awaitTermination(10, TimeUnit.SECONDS));
    }
}
