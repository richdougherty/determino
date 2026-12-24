package examples;

import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.concurrent.Callable;

/**
 * Plugins: classes loaded by class loaders the program makes, as an application server or a test runner has them, of the
 * names of the program's own classes too. Each {@code Callable} is one plugin.
 */
public class Plugins {
    static int x;
    static int y;
    static Plugins last;

    int f;
    Other other = new Other();

    public static class Other {
        static int s = 4;
        static volatile int v;

        int g = 3;
        Plugins back;
    }

    /** Another class's statics. */
    public static class Statics implements Callable<String> {
        @Override
        public String call() {
            x = 7;
            Other.s++;
            return x + " " + Other.s + " " + y;
        }
    }

    /** Another class's fields. */
    public static class Fields implements Callable<String> {
        @Override
        public String call() {
            Plugins p = new Plugins();
            p.f = 2;
            p.other.g++;
            p.other.back = p;
            last = p;
            return p.f + " " + p.other.g + " " + (p.other.back == p) + " " + (last == p);
        }
    }

    /** Its superclass's fields, by its own name. */
    public static class Inherited extends Other implements Callable<String> {
        int h;

        @Override
        public String call() {
            g = 9;
            h = 1;
            s = 8;
            back = new Plugins();
            return g + " " + h + " " + s + " " + back.f;
        }
    }

    /** Reflection, a field's updater and a class by name find the plugin's own classes. */
    public static class ByName implements Callable<String> {
        volatile int n;

        @Override
        public String call() throws Exception {
            var updater = java.util.concurrent.atomic.AtomicIntegerFieldUpdater.newUpdater(ByName.class, "n");
            updater.incrementAndGet(this);
            java.lang.reflect.Field g = Other.class.getDeclaredField("g");
            Other o = new Other();
            g.setInt(o, 6);
            Class<?> named = Class.forName("examples.Plugins$Other", true, getClass().getClassLoader());
            Class<?> map = getClass().getClassLoader().loadClass("java.util.HashMap");
            return n + " " + o.g + " " + (named == Other.class) + " " + (map == java.util.HashMap.class);
        }
    }

    /** Store buffering. */
    public static class Buffered implements Callable<String> {
        @Override
        public String call() throws Exception {
            int[] r = new int[2];
            Thread a = new Thread(() -> {
                x = 1;
                r[0] = y;
            });
            Thread b = new Thread(() -> {
                y = 1;
                r[1] = x;
            });
            a.start();
            b.start();
            a.join();
            b.join();
            return r[0] + " " + r[1];
        }
    }

    /** A volatile of another class's publishes. */
    public static class Published implements Callable<String> {
        @Override
        public String call() throws Exception {
            int[] r = new int[2];
            Thread a = new Thread(() -> {
                x = 1;
                Other.v = 1;
            });
            Thread b = new Thread(() -> {
                r[0] = Other.v;
                r[1] = x;
            });
            a.start();
            b.start();
            a.join();
            b.join();
            return r[0] + " " + r[1];
        }
    }

    public static class Locked implements Callable<String> {
        int n;

        @Override
        public String call() throws Exception {
            Runnable w = () -> {
                synchronized (this) {
                    n++;
                }
            };
            Thread a = new Thread(w);
            Thread b = new Thread(w);
            a.start();
            b.start();
            a.join();
            b.join();
            return "" + n;
        }
    }

    /** The loaders a program makes plugins' classes with. */
    enum Kind {
        /** Its own {@code defineClass}. */
        DEFINES,
        /** A {@code URLClassLoader} that looks at its own URLs first. */
        URLS_FIRST,
        /** A {@code URLClassLoader} beside the program: the platform's loader is its parent. */
        URLS_BESIDE
    }

    static ClassLoader loader(Kind kind) throws Exception {
        ClassLoader program = Plugins.class.getClassLoader();
        String self = Plugins.class.getResource("Plugins.class").toString();
        URL[] urls = {new URL(self.substring(0, self.length() - "examples/Plugins.class".length()))};
        return switch (kind) {
            case DEFINES -> new Defining(program);
            case URLS_FIRST -> new UrlsFirst(urls, program);
            case URLS_BESIDE -> new URLClassLoader(urls, ClassLoader.getPlatformClassLoader());
        };
    }

    /** Counts what it is asked for, forgetting that two threads may ask. */
    static class Counting extends ClassLoader {
        int asked;

        Counting() {
            super(Plugins.class.getClassLoader());
        }

        @Override
        public Class<?> loadClass(String name) throws ClassNotFoundException {
            asked++;
            return super.loadClass(name);
        }
    }

    /** The program's own race in its loader, when its own threads call it. */
    public static String counted() throws Exception {
        Counting loader = new Counting();
        Runnable ask = () -> {
            try {
                loader.loadClass("examples.Plugins");
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
        };
        Thread a = new Thread(ask);
        Thread b = new Thread(ask);
        a.start();
        b.start();
        a.join();
        b.join();
        return "" + loader.asked;
    }

    static class Defining extends ClassLoader {
        Defining(ClassLoader parent) {
            super(parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("examples.Plugins")) {
                return super.loadClass(name, resolve);
            }
            Class<?> c = findLoadedClass(name);
            if (c != null) {
                return c;
            }
            try (InputStream in = Plugins.class.getResourceAsStream(name.substring("examples.".length()) + ".class")) {
                byte[] b = in.readAllBytes();
                return defineClass(name, b, 0, b.length);
            } catch (java.io.IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    static class UrlsFirst extends URLClassLoader {
        UrlsFirst(URL[] urls, ClassLoader parent) {
            super(urls, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("examples.Plugins")) {
                return super.loadClass(name, resolve);
            }
            Class<?> c = findLoadedClass(name);
            return c != null ? c : findClass(name);
        }
    }

    /** Runs a plugin, in a class loader of that kind. */
    @SuppressWarnings("unchecked")
    static String run(Kind kind, String plugin) throws Exception {
        Class<?> c = loader(kind).loadClass("examples.Plugins$" + plugin);
        if (c.getClassLoader() == Plugins.class.getClassLoader()) {
            throw new IllegalStateException("the program's own class");
        }
        return ((Callable<String>) c.getConstructor().newInstance()).call();
    }

    /** The plugins with one outcome, in each kind of loader; the program's own statics keep their values. */
    public static String alone() throws Exception {
        StringBuilder s = new StringBuilder();
        for (Kind k : Kind.values()) {
            for (String p : new String[] {"Statics", "Fields", "Inherited", "ByName"}) {
                s.append(run(k, p)).append(", ");
            }
        }
        return s + "" + x + " " + Other.s;
    }

    public static String bufferedDefined() throws Exception {
        return run(Kind.DEFINES, "Buffered");
    }

    public static String bufferedUrls() throws Exception {
        return run(Kind.URLS_FIRST, "Buffered");
    }

    public static String bufferedBeside() throws Exception {
        return run(Kind.URLS_BESIDE, "Buffered");
    }

    public static String published() throws Exception {
        return run(Kind.URLS_FIRST, "Published");
    }

    public static String locked() throws Exception {
        return run(Kind.URLS_FIRST, "Locked");
    }

    /** What the program sees of its loaders' parents. */
    public static String parents() throws Exception {
        ClassLoader program = Plugins.class.getClassLoader();
        ClassLoader platform = ClassLoader.getPlatformClassLoader();
        URL[] none = {};
        return (new URLClassLoader(none).getParent() == ClassLoader.getSystemClassLoader())
                + " " + (new URLClassLoader(none, null).getParent() == null)
                + " " + (new URLClassLoader(none, null, null).getParent() == null)
                + " " + (URLClassLoader.newInstance(none, platform).getParent() == platform)
                + " " + (new Defining(program).getParent() == program)
                + " " + (program.getParent() == platform);
    }

    public static void main(String[] args) throws Exception {
        System.out.println(alone());
        System.out.println(parents());
    }
}
