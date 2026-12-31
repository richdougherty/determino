import java.util.ArrayList;
import java.util.List;

/** Whose assertions are on: as the JVM's options say, and as a loader is told. */
public class Assertions {
    public static class One {
        static boolean on() {
            boolean on = false;
            assert on = true;
            return on;
        }
    }

    public static class Two extends One {}

    /** Defines a class of this program anew, so that it asks again. */
    static class Loader extends ClassLoader {
        Loader() {
            super(Assertions.class.getClassLoader());
        }

        boolean asks(String name) throws Exception {
            Class<?> c = findLoadedClass(name);
            if (c == null) {
                byte[] b = Assertions.class.getResourceAsStream("/" + name + ".class").readAllBytes();
                c = defineClass(name, b, 0, b.length);
            }
            return c.desiredAssertionStatus();
        }

        String unknown() {
            return "asked for null: " + findLoadedClass(null);
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("this class: " + Assertions.class.desiredAssertionStatus() + ", run: " + One.on());
        System.out.println("the JDK's: " + String.class.desiredAssertionStatus());
        Loader l = new Loader();
        System.out.println("a loader's own: " + l.asks("Assertions$One"));
        l.setDefaultAssertionStatus(true);
        System.out.println("on for all: " + l.asks("Assertions$One"));
        l.setClassAssertionStatus("Assertions$One", false);
        System.out.println("off for one: " + l.asks("Assertions$One") + " " + l.asks("Assertions$Two"));
        l.setPackageAssertionStatus("", false);
        System.out.println("off for the package: " + l.asks("Assertions$Two"));
        l.clearAssertionStatus();
        System.out.println("cleared: " + l.asks("Assertions$One") + " " + l.asks("Assertions$Two"));
        System.out.println(l.unknown());
        List<String> found = new ArrayList<>();
        for (String name : new String[] {";", "a;b", "[", "a[", "", ".", "[;", "[L;", "[Lx", "a..b", "]", ","}) {
            try {
                found.add(Class.forName(name).getName());
            } catch (ClassNotFoundException e) {
                found.add(e.getMessage());
            }
        }
        System.out.println(found);
        System.gc();
    }
}
