/** Two threads each, for the compiler: what may be between two loads, or in a loop that waits. */
public class Passes {
    abstract static class Two extends Moves.Move {
        static Object other = "";
        static Class<?> some = Number.class;
        static long sink;
        int a() { x = 1; y = 1; return 0; }
    }

    static final class Clock extends Two {
        int b() { int i = y; sink = System.nanoTime(); int j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new Clock().run(new Clock()); }
    }

    static final class Asks extends Two {
        int b() { int i = y; Class<?> c = other.getClass(); int j = x; return c == null ? -1 : 10 * i + j; }
        public static void main(String[] args) throws Exception { new Asks().run(new Asks()); }
    }

    static final class Above extends Two {
        int b() { int i = y; boolean is = some.isAssignableFrom(Integer.class); int j = x; return is ? 10 * i + j : -1; }
        public static void main(String[] args) throws Exception { new Above().run(new Above()); }
    }

    static final class Sine extends Two {
        int b() { int i = y; double d = Math.sin(sink); int j = x; return d > 1 ? -1 : 10 * i + j; }
        public static void main(String[] args) throws Exception { new Sine().run(new Sine()); }
    }

    /** Which no load passes. */
    static final class Hash extends Two {
        int b() { int i = y; int h = System.identityHashCode(other); int j = x; return h == 1 ? -1 : 10 * i + j; }
        public static void main(String[] args) throws Exception { new Hash().run(new Hash()); }
    }

    /** Until it is told, or its time is up. */
    static final class Until extends Two {
        int a() { x = 1; return 0; }
        int b() { long end = System.nanoTime() + 3_600_000_000_000L; while (System.nanoTime() < end) { if (x != 0) { return 1; } } return 2; }
        public static void main(String[] args) throws Exception { new Until().run(new Until()); }
    }

    static final class Helped extends Two {
        int a() { x = 1; return 0; }
        static boolean isLate(long end) { return System.nanoTime() >= end; }
        int b() { long end = System.nanoTime() + 3_600_000_000_000L; while (!isLate(end)) { if (x != 0) { return 1; } } return 2; }
        public static void main(String[] args) throws Exception { new Helped().run(new Helped()); }
    }
}
