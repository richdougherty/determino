import java.lang.invoke.MethodHandles;
import java.lang.ref.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** What keeps a class loader and all its classes, once the program has let go of it. */
public class LoaderLeaks {
    /** Has a Plugin of its own, not that of the class path. */
    static class Own extends ClassLoader {
        Own() {
            super(LoaderLeaks.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("LoaderLeaks$Plugin")) return super.loadClass(name, resolve);
            synchronized (this) {
                Class<?> c = findLoadedClass(name);
                if (c != null) return c;
                try (var in = LoaderLeaks.class.getResourceAsStream(name + ".class")) {
                    byte[] b = in.readAllBytes();
                    return defineClass(name, b, 0, b.length);
                } catch (java.io.IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
        }
    }

    interface Use {
        Object use(Class<?> plugin) throws Throwable;
    }

    public interface Greets {
        String greets();
    }

    public enum Shape { ROUND }

    public static class PluginThing implements Greets, Runnable {
        static final Object[] BIG = new Object[10];
        static final ThreadLocal<Object> LOCAL = new ThreadLocal<>();
        static final CountDownLatch IN = new CountDownLatch(1), OUT = new CountDownLatch(1);
        public int n = 1;

        static { BIG[0] = new PluginThing(); }

        public String greets() { return "hello"; }

        public void run() {
            IN.countDown();
            try { OUT.await(); } catch (InterruptedException e) { }
        }

        public static Supplier<String> lambda() { return () -> "a lambda"; }
        public static Supplier<String> captures(String s) { return () -> s; }
        public static Object localOf(Object o) { LOCAL.set(o); return null; }
        public static Thread parks(boolean virtual) throws Exception {
            Runnable r = () -> new PluginThing().run();
            Thread t = virtual ? Thread.ofVirtual().start(r) : Thread.ofPlatform().daemon().start(r);
            IN.await();
            return t;
        }
        public static String text() { return "a text of " + "its own"; }
        public static void ends(Object t) throws Exception { OUT.countDown(); ((Thread) t).join(); }
        public static Object fails() { try { Object o = "x"; return (Integer) o; } catch (ClassCastException e) { return e; } }
    }

    public static class PluginFails {
        static { if (true) throw new IllegalStateException("never"); }
    }

    static final ReferenceQueue<Object> QUEUE = new ReferenceQueue<>();
    static final ClassValue<Object> VALUE = new ClassValue<>() {
        protected Object computeValue(Class<?> c) { return new Object(); }
    };
    static final ClassValue<Object> HOLDS = new ClassValue<>() {
        protected Object computeValue(Class<?> c) { return c; }
    };
    static final Map<Object, Object> WEAK = new WeakHashMap<>();

    static WeakReference<Object> make(Object[] kept, Use u) throws Throwable {
        Own loader = new Own();
        kept[0] = u.use(loader.loadClass("LoaderLeaks$PluginThing"));
        return new WeakReference<>(loader, QUEUE);
    }

    static boolean goes(WeakReference<Object> loader) throws Exception {
        for (int i = 0; i < 3 && loader.get() != null; i++) {
            System.gc();
            Thread.sleep(10);
        }
        return loader.get() == null;
    }

    static void say(String what, Use u) throws Throwable {
        Object[] kept = new Object[1];
        WeakReference<Object> loader = make(kept, u);
        boolean gone = goes(loader);
        String then = "";
        if (kept[0] != null) {
            Reference.reachabilityFence(kept);
            kept[0] = null;
            then = goes(loader) ? ", then gone" : ", and still there";
        }
        System.out.println(what + ": " + (gone ? "gone" : "stays") + then);
    }

    static Object call(Class<?> c, String method, Object... with) throws Exception {
        for (Method m : c.getMethods()) if (m.getName().equals(method)) return m.invoke(null, with);
        throw new NoSuchMethodException(method);
    }

    static Thread runs() {
        for (Thread t : Thread.getAllStackTraces().keySet()) if (t.getName().startsWith("Thread-")) return t;
        throw new IllegalStateException();
    }

    static Object made(Class<?> c) throws Exception {
        return c.getConstructor().newInstance();
    }

    public static void main(String[] args) throws Throwable {
        say("only loaded", c -> null);
        say("initialized, with itself in a static field", c -> { made(c); return null; });
        say("the class", c -> c);
        say("an array's class", c -> c.arrayType());
        say("an empty array", c -> Array.newInstance(c, 0));
        say("an object", c -> made(c));
        say("a method", c -> c.getMethod("greets"));
        say("a name", c -> c.getName());
        say("a lambda", c -> call(c, "lambda"));
        say("a lambda that captures", c -> call(c, "captures", "text"));
        say("what the lambda gave", c -> ((Supplier<?>) call(c, "lambda")).get());
        say("a text", c -> call(c, "text"));
        say("a method handle", c -> MethodHandles.lookup().unreflect(c.getMethod("greets")));
        say("a call by a method handle", c -> { MethodHandles.lookup().unreflect(c.getMethod("greets")).invokeWithArguments(made(c)); return null; });
        say("a var handle", c -> MethodHandles.lookup().findVarHandle(c, "n", int.class));
        say("a proxy", c -> Proxy.newProxyInstance(c.getClassLoader(), new Class<?>[] {Greets.class}, (p, m, a) -> "x"));
        say("a proxy that is let go", c -> { ((Greets) Proxy.newProxyInstance(c.getClassLoader(), new Class<?>[] {Greets.class}, (p, m, a) -> "x")).greets(); return null; });
        say("an exception with its frames", c -> call(c, "fails"));
        say("a class's initializer that failed", c -> {
            try { Class.forName("LoaderLeaks$PluginFails", true, c.getClassLoader()); } catch (ExceptionInInitializerError e) { }
            return null;
        });
        say("a class that isn't there", c -> {
            try { Class.forName("Nothing", true, c.getClassLoader()); } catch (ClassNotFoundException e) { }
            return null;
        });
        say("its module", c -> c.getModule());
        say("its package", c -> c.getPackage());
        say("a weak map's key", c -> { WEAK.put(c, "value"); return null; });
        say("a weak map's key and value", c -> { WEAK.put(c, made(c)); return null; });
        WEAK.clear();
        say("a ClassValue", c -> { VALUE.get(c); return null; });
        say("a ClassValue that holds the class", c -> { HOLDS.get(c); return null; });
        say("a soft reference", c -> new SoftReference<>(c));
        say("a weak reference", c -> new WeakReference<>(c));
        say("a thread local's value", c -> { call(c, "localOf", made(c)); return null; });
        say("a thread local's value, plain", c -> { call(c, "localOf", "text"); return null; });
        Thread.currentThread().setContextClassLoader(LoaderLeaks.class.getClassLoader());
        say("a thread's context loader", c -> { Thread.currentThread().setContextClassLoader(c.getClassLoader()); return null; });
        Thread.currentThread().setContextClassLoader(LoaderLeaks.class.getClassLoader());
        for (boolean virtual : new boolean[] {false, true}) {
            Object[] kept = new Object[1];
            WeakReference<Object> loader = make(kept, c -> { call(c, "ends", call(c, "parks", virtual)); return null; });
            System.out.println((virtual ? "a virtual" : "a") + " thread that ended: " + (goes(loader) ? "gone" : "stays"));
            Class<?>[] of = new Class<?>[1];
            loader = make(kept, c -> { of[0] = c; return call(c, "parks", virtual); });
            WeakReference<Class<?>> c = new WeakReference<>(of[0]);
            of[0] = null;
            Object t = kept[0];
            if (!virtual) { t = null; kept[0] = null; }
            System.out.println("one that runs its code: " + (goes(loader) ? "gone" : "stays"));
            call(c.get(), "ends", virtual ? t : runs());
            t = null;
            kept[0] = null;
            System.out.println("and has ended: " + (goes(loader) ? "gone" : "stays"));
        }
        int n = 0;
        while (QUEUE.poll() != null) n++;
        System.out.println("told of " + n);
        var beans = java.lang.management.ManagementFactory.getClassLoadingMXBean();
        System.out.println("unloaded some: " + (beans.getUnloadedClassCount() > 30));
    }
}
