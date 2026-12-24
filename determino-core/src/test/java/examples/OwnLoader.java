package examples;

import java.io.InputStream;

/**
 * A class loader of the program's own, as a script engine or a plugin system has, that defines classes itself: their
 * static initialisers, a superclass's and an interface's among them, run at their first use.
 */
public class OwnLoader {
    public static int initialised;

    public static class Base {
        static final Integer BASE = Integer.valueOf(5);
    }

    public interface Named {
        String NAME = new String("named");

        default String name() {
            return NAME;
        }
    }

    public static class Plugin extends Base implements Named {
        static final Integer[] VALUES = {1, 2};
        static int uses;

        static {
            initialised++;
        }

        @Override
        public String toString() {
            uses++;
            return BASE + " " + name() + " " + VALUES[1] + " " + uses;
        }
    }

    public static class Broken {
        static final int N = Integer.parseInt("x");
    }

    static class Loader extends ClassLoader {
        /** Its parent the program's loader, or the JVM's own (Rhino's: it asks the program's loader by itself). */
        Loader(boolean child) {
            super(child ? OwnLoader.class.getClassLoader() : getSystemClassLoader());
        }

        /** Its own classes first: the parent has one of each name too. */
        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("examples.OwnLoader$")) {
                return OwnLoader.class.getClassLoader().loadClass(name);
            }
            Class<?> c = findLoadedClass(name);
            if (c != null) {
                return c;
            }
            try (InputStream in = OwnLoader.class.getResourceAsStream(name.substring("examples.".length()) + ".class")) {
                byte[] b = in.readAllBytes();
                return defineClass(name, b, 0, b.length);
            } catch (java.io.IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    /** Two loaders' classes of one name, and the parent's: each has statics of its own. */
    public static String each() throws Exception {
        StringBuilder s = new StringBuilder();
        for (ClassLoader l : new ClassLoader[] {new Loader(true), new Loader(false), OwnLoader.class.getClassLoader()}) {
            Object o = l.loadClass("examples.OwnLoader$Plugin").getConstructor().newInstance();
            s.append(o).append(", ").append(o).append("; ");
        }
        return s + "" + initialised;
    }

    /** An initialiser that throws: an error at the first use, and another at each later one. */
    public static String broken() throws Exception {
        ClassLoader own = new Loader(true);
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 2; i++) {
            try {
                Class.forName("examples.OwnLoader$Broken", true, own);
            } catch (LinkageError e) {
                s.append(e.getClass().getSimpleName()).append(' ');
            }
        }
        return s.toString().trim();
    }

    public static void main(String[] args) throws Exception {
        System.out.println(each());
        System.out.println(broken());
    }
}
