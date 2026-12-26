import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Classes that a program's own loader defines: beside others of the same name, and asked for by the JVM itself. */
public class Loaders {
    public interface Says { String says(); }

    public static class Base { protected String base() { return "base"; } String own() { return "own"; } }

    enum Kind { ONE, TWO }

    record Pair(int a, String b) {}

    public static class Part extends Base implements Says {
        static int made;
        final int number = ++made;
        private int secret = 7;
        String own() { return "part's"; }
        class Inner { int reads() { return secret; } }
        public String says() {
            Supplier<String> s = () -> "lambda " + number + new Inner().reads();
            Object[] all = new Part[] {this};
            Kind k = Kind.TWO;
            String of = switch (k) { case ONE -> "one"; case TWO -> "two"; };
            return s.get() + base() + own() + (all instanceof Part[]) + of + new Pair(1, "b") + new Pair(1, "c").equals(new Pair(1, "c"));
        }
    }

    public static class Fails implements Says {
        public String says() {
            try {
                throw new Gone();
            } catch (Gone e) {
                return "caught " + e.getClass().getSimpleName();
            }
        }
    }

    public static class Gone extends RuntimeException {}

    public static class Lacks implements Says { public String says() { return "" + new Missing(); } }

    public static class Missing {}

    public static class Below extends Missing {}

    /** Defines this file's own classes anew, but for those named, and says what it is asked for. */
    static class Own extends ClassLoader {
        final List<String> asked = new ArrayList<>();
        final String without;
        Own(String name, String without) { super(name, Loaders.class.getClassLoader()); this.without = without; }

        Class<?> there(String name) { return findLoadedClass(name); }

        Class<?> again(String name, byte[] b) { return defineClass(name, b, 0, b.length); }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            asked.add(name);
            Class<?> c = findLoadedClass(name);
            if (c != null) return c;
            if (name.contains(without)) throw new ClassNotFoundException("without " + name);
            if (!name.startsWith("Loaders") || name.endsWith("Says")) return super.loadClass(name, resolve);
            try (InputStream in = Loaders.class.getResourceAsStream(name + ".class")) {
                byte[] b = in.readAllBytes();
                return defineClass(name, b, 0, b.length);
            } catch (java.io.IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    static Says of(ClassLoader l, String name) throws Exception {
        return (Says) l.loadClass("Loaders$" + name).getDeclaredConstructor().newInstance();
    }

    public static void main(String[] args) throws Exception {
        Own one = new Own("one", "-"), two = new Own(null, "Missing");
        Says a = of(one, "Part"), b = of(two, "Part"), c = new Part();
        System.out.println(a.says());
        System.out.println(b.says());
        System.out.println(of(one, "Part").says());
        System.out.println(c.says());
        // These two only HotSpot's verifier asks for, before the class is first used.
        one.asked.removeAll(List.of("java.lang.Throwable", "java.lang.MatchException"));
        System.out.println(one.asked);
        System.out.println(a.getClass() + " " + a.getClass().getName() + " " + (a.getClass() == b.getClass()) + (a.getClass() == c.getClass()));
        System.out.println(a.getClass().getClassLoader() == one);
        System.out.println(a.getClass().getClassLoader().getName() + " " + two.getName() + " " + a.getClass().getModule().equals(one.getUnnamedModule()));
        System.out.println(a instanceof Part);
        System.out.println(a.getClass().getSuperclass().getClassLoader() == one);
        System.out.println(a.getClass().getInterfaces()[0] == Says.class);
        System.out.println(a.getClass().arrayType() + " " + a.getClass().getEnclosingClass() + " " + (a.getClass().getEnclosingClass() == Loaders.class));
        System.out.println(java.util.Arrays.toString(a.getClass().getDeclaredFields()));
        try {
            Part p = (Part) a;
        } catch (ClassCastException e) {
            System.out.println(e.getMessage().replaceAll("@[0-9a-f]+", "@"));
        }
        try {
            Part p = (Part) b;
        } catch (ClassCastException e) {
            System.out.println(e.getMessage().replaceAll("@[0-9a-f]+", "@"));
        }
        System.out.println(of(two, "Fails").says());
        two.asked.clear();
        for (int i = 0; i < 2; i++) {
            try {
                of(two, "Lacks").says();
            } catch (NoClassDefFoundError e) {
                System.out.println(e + " " + e.getCause());
            }
        }
        System.out.println(two.asked);
        try {
            of(two, "Below");
        } catch (NoClassDefFoundError e) {
            System.out.println(e + " " + e.getCause());
        }
        try {
            Class.forName("Loaders$Missing", true, two);
        } catch (ClassNotFoundException e) {
            System.out.println(e + " " + e.getCause());
        }
        System.out.println(Class.forName("Loaders$Kind", true, one).getEnumConstants()[1]);
        System.out.println(Class.forName("[LLoaders$Kind;", true, one).getComponentType().getClassLoader().getName());
        System.out.println(Class.forName("Loaders$Kind", false, one) == one.there("Loaders$Kind"));
        try (InputStream in = Loaders.class.getResourceAsStream("Loaders$Base.class")) {
            byte[] bytes = in.readAllBytes();
            one.again("Loaders$Base", bytes);
        } catch (LinkageError e) {
            System.out.println(e.toString().replaceAll("@[0-9a-f]+", "@"));
        }
        try {
            a.getClass().getMethod("throwsNothing");
        } catch (NoSuchMethodException e) {
            System.out.println(e.getMessage());
        }
        Object thrower = Class.forName("Loaders$Gone", true, one).getDeclaredConstructor().newInstance();
        System.out.println(((Throwable) thrower).getStackTrace().length > 0);
    }
}
