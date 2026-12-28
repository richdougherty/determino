import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.Set;

/** What two loaders had to agree on is over once one of them was collected. */
public class AgreesNoMore {
    public static class Other { }
    public static class Holder { public Other gives() { return null; } }
    public static class Calls implements Runnable { public void run() { new Holder().gives(); } }

    static class Own extends ClassLoader {
        final Set<String> own;
        Own(String name, ClassLoader above, String... own) {
            super(name, above);
            this.own = Set.of(own);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            Class<?> c = findLoadedClass(name);
            if (c != null) return c;
            if (!own.contains(name.substring(name.indexOf('$') + 1))) return super.loadClass(name, resolve);
            try (InputStream in = AgreesNoMore.class.getResourceAsStream(name + ".class")) {
                byte[] b = in.readAllBytes();
                return defineClass(name, b, 0, b.length);
            } catch (java.io.IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    /** The one below has a class of that name first, and calls a method of the other's with it in the signature. */
    static WeakReference<ClassLoader> agrees(ClassLoader above) throws Exception {
        Own below = new Own("below", above, "Calls", "Other");
        below.loadClass("AgreesNoMore$Other");
        ((Runnable) below.loadClass("AgreesNoMore$Calls").getDeclaredConstructor().newInstance()).run();
        return new WeakReference<>(below);
    }

    static void tries(ClassLoader above) {
        try {
            System.out.println(above.loadClass("AgreesNoMore$Other"));
        } catch (Throwable e) {
            System.out.println(e.toString().replaceAll("@[0-9a-f]+", "@..."));
        }
    }

    public static void main(String[] args) throws Exception {
        Own above = new Own("above", AgreesNoMore.class.getClassLoader(), "Holder", "Other");
        WeakReference<ClassLoader> below = agrees(above);
        ClassLoader held = below.get();
        tries(above);
        System.out.println("there: " + (held != null));
        java.lang.ref.Reference.reachabilityFence(held);
        held = null;
        while (below.get() != null) {
            System.gc();
            Thread.sleep(10);
        }
        tries(above);
    }
}
