import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** What the check of a class before its first use loads, and what it finds wrong. In which order it goes through the
 * methods isn't laid down: no class here has two that load different ones. */
public class Verifies {
    static class Base {
        protected int kept = 3;

        protected int three() {
            return kept;
        }
    }

    static class Left extends Base implements Runnable {
        public void run() {}
    }

    static class Right extends Base {}

    static class Unused {}

    static class Trouble extends RuntimeException {}

    static class Shapes {
        static Base merges(boolean b) {
            Base x = b ? new Left() : new Right();
            return x;
        }

        static Runnable toInterface(Left l) {
            return l;
        }

        static Base[] arrays(Left[] all) {
            return all;
        }

        static Object toObject(Unused u) {
            return u;
        }

        static long loops(long[] a, double d) {
            long sum = 0;
            for (int i = 0; i < a.length; i++) {
                sum += a[i] << i;
                if (sum > 100) d -= sum;
                else if (d < 0) continue;
                sum ^= (long) d;
            }
            return sum;
        }

        static String switches(String s, int n) {
            switch (s) {
                case "a": return "A" + n;
                case "bb": n += 2;
            }
            return switch (n) { case 1, 2, 3 -> "few"; case 100 -> "many"; default -> s + (n > 5 ? 1L : 2L); };
        }
    }

    static class Catches {
        static int catches(int n) {
            int k = 1;
            try {
                k = 10 / n;
                if (k == 5) throw new Trouble();
            } catch (Trouble | ArithmeticException e) {
                k += 100;
            } finally {
                k++;
            }
            return k;
        }
    }

    static class Below extends Left {
        int own;

        Below(int n) {
            this(n, n > 1 ? "x" : null);
        }

        Below(int n, String s) {
            super();
            own = n + (s == null ? 0 : s.length()) + kept + super.three();
        }

        int[][] many() {
            int[][] all = new int[2][own];
            all[1][0] += own++ == 0 ? 1 : 2;
            return all.clone();
        }

    }

    /** Defines this program's classes itself, and tells what it is asked for. */
    static class Own extends ClassLoader {
        final List<String> asked = new ArrayList<>();
        final String without;
        final int[] broken;

        Own(String without, int... broken) {
            super(null);
            this.without = without;
            this.broken = broken;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            String shown = name.substring(name.indexOf('$') + 1);
            asked.add(shown);
            if (shown.equals(without)) throw new ClassNotFoundException("no " + shown);
            try (InputStream in = Verifies.class.getResourceAsStream("/" + name.replace('.', '/') + ".class")) {
                byte[] b = in.readAllBytes();
                if (broken.length > 0) breaks(b);
                return defineClass(name, b, 0, b.length);
            } catch (java.io.IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }

        /** Puts one byte for another where these stand in a row. */
        void breaks(byte[] b) {
            for (int i = 0; i + broken.length - 1 <= b.length; i++) {
                int k = 0;
                while (k < broken.length - 1 && b[i + k] == (byte) broken[k]) k++;
                if (k == broken.length - 1) b[i] = (byte) broken[k];
            }
        }
    }

    static void uses(String name, Own loader) {
        String said;
        try {
            Class<?> c = Class.forName("Verifies$" + name, false, loader);
            loader.asked.add("-");
            Class.forName("Verifies$" + name, true, loader);
            said = "is right";
            loader.asked.add("-");
            c.getDeclaredMethods();
        } catch (Throwable e) {
            said = e.toString().lines().limit(1).toList() + " because of " + e.getCause();
        }
        System.out.println(name + " " + said + ", asked for " + loader.asked);
    }

    public static void main(String[] args) throws Exception {
        uses("Shapes", new Own(""));
        uses("Below", new Own(""));
        for (String without : List.of("Right", "Base", "Unused", "Left")) uses("Shapes", new Own(without));
        Own twice = new Own("Trouble");
        uses("Catches", new Own(""));
        uses("Catches", twice);
        uses("Catches", twice);
        // iload_0, iload_1, iadd, ireturn: other instructions for the last or the first.
        uses("Adds", new Own("", 0x1a, 0x1b, 0x60, 0xac, 0x1e));
        uses("Adds", new Own("", 0x1b, 0x60, 0xac, 0x2b));
        uses("Adds", new Own("", 0x60, 0xac, 0x61));
        uses("Adds", new Own("", 0x60, 0xac, 0x57));
        uses("Adds", new Own("", 0x60, 0xac, 0));
        uses("Adds", new Own("", 0xac, 0, 0, 0, 1, 0xb0));
        uses("Adds", new Own("", 0xac, 0, 0, 0, 1, 0));
        uses("Adds", new Own("", 0xac, 0, 0, 0, 1, 0xb1));
        System.out.println(Shapes.loops(new long[] {1, 2, 3}, 4) + " " + Catches.catches(2) + Shapes.switches("bb", 1));
        System.out.println(new Below(2).many().length);
    }

    static class Adds {
        static int two(int a, int b) {
            return a + b;
        }
    }
}
