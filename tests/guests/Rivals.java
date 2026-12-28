import java.io.InputStream;

/** Two threads want one class of a program's own loader at once. */
public class Rivals {
    static class Kid {}

    static byte[] kid() throws ClassNotFoundException {
        try (InputStream in = Rivals.class.getResourceAsStream("Rivals$Kid.class")) {
            return in.readAllBytes();
        } catch (java.io.IOException e) {
            throw new ClassNotFoundException("Rivals$Kid", e);
        }
    }

    /** Says that it can do several things at once, and then takes no care of it. */
    static class Careless extends ClassLoader {
        static { registerAsParallelCapable(); }

        @Override
        public Class<?> loadClass(String name) throws ClassNotFoundException {
            if (!name.equals("Rivals$Kid")) return super.loadClass(name);
            byte[] b = kid();
            return defineClass(name, b, 0, b.length);
        }
    }

    /** Says nothing: the JVM holds its monitor when it calls it. */
    static class Plain extends ClassLoader {
        @Override
        public Class<?> loadClass(String name) throws ClassNotFoundException {
            if (!name.equals("Rivals$Kid")) return super.loadClass(name);
            Class<?> c = findLoadedClass(name);
            if (c != null) return c;
            byte[] b = kid();
            held = Thread.holdsLock(this);
            return defineClass(name, b, 0, b.length);
        }
    }

    static volatile boolean held;
    static final Object[] found = new Object[2];

    static void both(ClassLoader l) throws InterruptedException {
        Thread[] all = new Thread[2];
        for (int i = 0; i < 2; i++) {
            int n = i;
            all[i] = new Thread(() -> {
                try {
                    found[n] = Class.forName("Rivals$Kid", false, l);
                } catch (Throwable t) {
                    found[n] = t.getClass();
                }
            });
        }
        all[0].start();
        all[1].start();
        all[0].join();
        all[1].join();
        System.out.println(found[0] + " " + found[1] + " " + (found[0] == found[1]) + " " + held);
    }

    public static void main(String[] args) throws InterruptedException {
        both(new Careless());
    }

    static class Held {
        public static void main(String[] args) throws InterruptedException {
            both(new Plain());
        }
    }
}
