import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;

/** What classes of a program's own loader may do with those of another, and what the JDK says about them. */
public class Apart {
    static class Open {
        private int hidden = 1;
        int near = 2;
        static int fixed = 3;
        protected int kept = 4;
        public int all = 5;
        Open() {}
        public Open(int i) {}
        private static int own() { return 6; }
        int beside(String s, int[] i) { return 7; }
    }

    static class Secret {}

    public static class Wide {
        int near = 1;
        static int fixed = 2;
        protected int kept = 3;
        protected static int shared = 4;
        public int all = 5;
        public Wide() {}
        Wide(int i) {}
        void beside(String s, int[] i) {}
        protected Wide(String s) {}
        protected static long above(Wide w) { return 6; }
    }

    interface Tells { int tells(); }

    /** Each asks one thing of the class beside it. */
    public static class Asks implements Callable<String> {
        public String call() {
            String out = "";
            for (int i = 0; i < 20; i++) {
                try {
                    out += i + ": " + ask(i) + "\n";
                } catch (LinkageError e) {
                    out += i + ": " + e.toString().replaceAll("@[0-9a-f]+", "@") + "\n";
                }
            }
            return out;
        }

        static Object ask(int i) {
            return switch (i) {
                case 0 -> new Open(1).all;
                case 1 -> new Open(1).hidden;
                case 2 -> new Open(1).near;
                case 3 -> Open.fixed;
                case 4 -> new Open(1).kept;
                case 5 -> new Open().all;
                case 6 -> Open.own();
                case 7 -> new Open(1).beside("", null);
                case 8 -> new Secret() == null;
                case 9 -> new Wide().near;
                case 10 -> Wide.fixed;
                case 11 -> new Wide().kept;
                case 12 -> Wide.shared;
                case 13 -> new Wide().all;
                case 14 -> new Wide(1);
                case 15 -> { new Wide().beside("", null); yield 0; }
                case 16 -> new Wide("");
                case 17 -> Wide.above(null);
                case 18 -> new Secret[0].length + new Secret[1][1].length;
                default -> { Tells t = () -> 9; yield t.tells(); }
            };
        }
    }

    @Retention(RetentionPolicy.RUNTIME) @interface Says { Class<?> value(); Side side() default Side.LEFT; }

    enum Side { LEFT, RIGHT }

    public interface Joins { Sorted joins(Sorted a, Side[] b); }

    public static class Sorted implements Serializable {
        final int n;
        public Sorted(int n) { this.n = n; }
        public String toString() { return "sorted " + n; }
    }

    static class Lower extends Sorted { Lower(int n) { super(n); } }

    static class Odd extends RuntimeException { Odd(String s) { super(s); } }

    @Says(value = Sorted.class, side = Side.RIGHT)
    public static class Whole implements Callable<String> {
        static int count;
        Sorted[][] many = new Sorted[2][3];
        public Side[] sides(Sorted s, Lower... l) { return Side.values(); }

        static Lower made(MethodHandle h) {
            try {
                return (Lower) h.invokeExact(3);
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }

        public String call() throws Exception {
            String out = "";
            Object lowers = new Lower[1];
            out += (lowers instanceof Sorted[]) + " " + (many instanceof Object[][]) + " " + many.getClass().getName();
            out += " " + (many[0].getClass() == Sorted[].class) + " " + ++count + "\n";
            Says says = Whole.class.getAnnotation(Says.class);
            out += says.value().getName() + " " + (says.value() == Sorted.class) + " " + (says.side() == Side.RIGHT) + "\n";
            var m = Whole.class.getMethod("sides", Sorted.class, Lower[].class);
            out += m + " " + ((Side[]) m.invoke(this, new Sorted(1), new Lower[0])).length + "\n";
            Joins j = (Joins) Proxy.newProxyInstance(Whole.class.getClassLoader(), new Class<?>[] {Joins.class},
                (p, of, with) -> with[0]);
            out += j.joins(new Lower(4), null) + " " + (j.getClass().getClassLoader() == Whole.class.getClassLoader()) + "\n";
            var bytes = new ByteArrayOutputStream();
            try (var o = new ObjectOutputStream(bytes)) { o.writeObject(new Sorted(8)); }
            try (var in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
                out += ((Sorted) in.readObject()) + "\n";
            }
            var made = MethodHandles.lookup().findConstructor(Lower.class, MethodType.methodType(void.class, int.class));
            out += made(made) + " " + MethodType.methodType(Sorted.class, Side.class) + "\n";
            try {
                throw new Odd("odd");
            } catch (IllegalStateException | Odd e) {
                StackTraceElement t = e.getStackTrace()[0];
                out += e.getMessage() + " " + t.getClassLoaderName() + " " + t.getClassName() + "." + t.getMethodName() + " " + t + "\n";
            }
            out += Class.forName("Apart$Side").getClassLoader() == Whole.class.getClassLoader();
            out += " " + Whole.class.getPackageName().isEmpty() + Whole.class.getPackage().getName().isEmpty();
            out += " " + Whole.class.getNestHost() + (Whole.class.getNestHost() == Whole.class) + Whole.class.isNestmateOf(Lower.class);
            return out + " " + Arrays.asList(Whole.class.getSimpleName(), Whole.class.getTypeName(), Whole.class.isMemberClass());
        }
    }

    static class Loop extends Loup {}

    static class Loup extends Loip {}

    static class Loip {}

    static byte[] bytes(String name) {
        try (InputStream in = Apart.class.getResourceAsStream(name + ".class")) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /** Defines those named, has none of others, and leaves the rest to the one above. */
    static class Picks extends ClassLoader {
        static { registerAsParallelCapable(); }
        final List<String> own, none;
        ProtectionDomain domain;
        Picks(String name, List<String> own, List<String> none) { super(name, Apart.class.getClassLoader()); this.own = own; this.none = none; }

        byte[] bytes(String name) { return Apart.bytes(name); }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> c = findLoadedClass(name);
                if (c != null) return c;
                String last = name.substring(name.indexOf('$') + 1);
                if (none.contains(last)) throw new ClassNotFoundException("none: " + last);
                if (!name.startsWith("Apart") || !own.contains("*") && !own.contains(last)) return super.loadClass(name, resolve);
                return defineClass(name, ByteBuffer.wrap(bytes(name)), domain);
            }
        }

        Class<?> as(String name, byte[] b) { return defineClass(name, b, 0, b.length); }

        String has(String name) { return findLoadedClass(name) + ""; }
    }

    @SuppressWarnings("unchecked")
    static String call(ClassLoader l, String name) throws Exception {
        return ((Callable<String>) Class.forName("Apart$" + name, true, l).getDeclaredConstructor().newInstance()).call();
    }

    interface Risky { Object run() throws Throwable; }

    static void say(Risky r) {
        String s;
        try {
            s = r.run() + "";
        } catch (Throwable t) {
            s = t + " | " + t.getCause();
        }
        System.out.println(s.replaceAll("@[0-9a-f]+", "@"));
    }

    public static void main(String[] args) throws Exception {
        say(() -> new Odd("").getStackTrace()[0].getClassLoaderName());
        say(() -> call(new Picks("asks", List.of("Asks"), List.of()), "Asks"));
        say(() -> call(new Picks("both", List.of("Asks", "Open", "Secret"), List.of()), "Asks"));
        say(() -> call(new Picks("lone", List.of("Asks", "Open", "Secret"), List.of("Apart")), "Asks"));
        say(() -> call(new Picks("whole", List.of("*"), List.of()), "Whole"));
        URL place = Apart.class.getProtectionDomain().getCodeSource().getLocation();
        URLClassLoader files = new URLClassLoader("files", new URL[] {place}, null);
        say(() -> call(files, "Whole"));
        say(() -> call(files, "Whole").startsWith("true"));
        say(() -> files.loadClass("Apart$Whole").getProtectionDomain().getCodeSource().getLocation().equals(place));
        say(() -> files.loadClass("Apart$None"));
        Picks p = new Picks("picks", List.of("Open"), List.of());
        say(() -> p.has("Apart$Open") + p.has("Apart$Secret") + p.has("java.lang.String"));
        say(() -> Class.forName("Apart$Open", false, p) == p.loadClass("Apart$Open"));
        say(() -> Class.forName("Apart$Secret", false, p) == Secret.class);
        say(() -> p.has("Apart$Open") + p.has("Apart$Secret") + p.has("java.lang.String"));
        say(() -> p.loadClass("Apart$Open").getProtectionDomain().getCodeSource());
        say(() -> p.loadClass("Apart$Open").getProtectionDomain().getClassLoader() == p);
        say(() -> p.as("Apart$Other", bytes("Apart$Lower")));
        say(() -> p.as("java.lang.Mine", bytes("Apart$Lower")));
        say(() -> p.as("Apart$Lower", new byte[] {1, 2, 3, 4, 5, 6, 7, 8}));
        say(() -> p.as(null, bytes("Apart$Lower")) + " " + p.loadClass("Apart$Lower").getSuperclass().getClassLoader().getName());
        say(() -> Class.forName("Apart/Open", false, p));
        say(() -> Class.forName("[[LApart$Open;", false, p) + " " + Class.forName("[[LApart$None;", false, p));
        say(() -> Class.forName("[I", false, p) + " " + Class.forName("[Ljava.lang.String;", false, p));
        Picks loop = new Picks("loop", List.of("Loop", "Loup"), List.of()) {
            byte[] bytes(String name) {
                String s = new String(Apart.bytes(name), StandardCharsets.ISO_8859_1);
                return s.replace("Loip", "Loop").getBytes(StandardCharsets.ISO_8859_1);
            }
        };
        say(() -> loop.loadClass("Apart$Loop"));
        say(() -> loop.loadClass("Apart$Loup"));
        say(() -> new Picks("null", List.of(), List.of()) {
            protected Class<?> loadClass(String name, boolean resolve) { return null; }
        }.as(null, bytes("Apart$Lower")));
        say(() -> new Picks("wrong", List.of(), List.of()) {
            protected Class<?> loadClass(String name, boolean resolve) { return String.class; }
        }.as(null, bytes("Apart$Lower")));
        say(() -> new Picks("odd", List.of(), List.of()) {
            protected Class<?> loadClass(String name, boolean resolve) { throw new Odd("on purpose"); }
        }.as(null, bytes("Apart$Lower")));
    }
}
