import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;

/** The declaring class of classes within a method, and what each JVM says if the class around them doesn't list them. */
public class Enclosed {
    public static class Around implements Supplier<Class<?>[]> {
        class Member { }

        @Override
        public Class<?>[] get() {
            class Local { class Deeper { } }
            return new Class<?>[] { Member.class, Local.class, Local.Deeper.class, new Object() { }.getClass() };
        }
    }

    /** Makes classes of its own of those here; Around's file names no classes within it if `forgets`. */
    static class Own extends ClassLoader {
        final boolean forgets;
        Own(boolean forgets) { this.forgets = forgets; }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("Enclosed$Around")) return super.loadClass(name, resolve);
            Class<?> c = findLoadedClass(name);
            if (c != null) return c;
            try (InputStream in = Enclosed.class.getResourceAsStream(name + ".class")) {
                String file = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
                // An attribute that no JVM knows is passed over.
                if (forgets && name.equals("Enclosed$Around")) file = file.replace("InnerClasses", "Unknown name");
                byte[] b = file.getBytes(StandardCharsets.ISO_8859_1);
                return defineClass(name, b, 0, b.length);
            } catch (java.io.IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        for (boolean forgets : new boolean[] { false, true }) {
            var around = (Supplier<?>) new Own(forgets).loadClass("Enclosed$Around").getConstructor().newInstance();
            for (Class<?> c : (Class<?>[]) around.get()) {
                String said;
                try {
                    said = String.valueOf(c.getDeclaringClass());
                } catch (IncompatibleClassChangeError e) {
                    said = e.toString();
                }
                System.out.println(c.getName() + ": " + said);
            }
        }
    }
}
