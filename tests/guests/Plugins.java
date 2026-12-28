import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/** A program with plugins that forgets one of the two places where it has registered them. */
public class Plugins {
    /** Plugins' classes come from another loader each. */
    static class PluginLoader extends ClassLoader {
        PluginLoader() {
            super(Plugins.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.equals("Plugins$Clock")) {
                return super.loadClass(name, resolve);
            }
            try (var in = Plugins.class.getResourceAsStream(name + ".class")) {
                byte[] b = in.readAllBytes();
                return defineClass(name, b, 0, b.length);
            } catch (java.io.IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    public static class Clock implements Runnable {
        public void run() {
            System.out.println("tick");
        }
    }

    static final List<Runnable> plugins = new ArrayList<>();
    static final List<Runnable> atExit = new ArrayList<>();
    static WeakReference<ClassLoader> last;

    static void load() throws Exception {
        ClassLoader loader = new PluginLoader();
        Runnable plugin = (Runnable) loader.loadClass("Plugins$Clock").getConstructor().newInstance();
        plugins.add(plugin);
        atExit.add(plugin);
        last = new WeakReference<>(loader);
    }

    static void unload() {
        plugins.clear();
    }

    public static void main(String[] args) throws Exception {
        load();
        unload();
        System.gc();
        System.out.println(last.get() == null ? "unloaded" : "leaked");
    }
}
