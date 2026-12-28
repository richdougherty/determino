import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.module.Configuration;
import java.lang.module.ModuleFinder;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/// What the JDK's modules let a program do, and what they refuse it. Run without options, and with `java.lang` opened and
/// `jdk.internal.misc` exported.
public class Main {
    interface Does {
        Object it() throws Throwable;
    }

    /// The identity hash of a module without a name differs from run to run, and the JDK's version from day to day.
    static String plain(Object o) {
        return String.valueOf(o).replaceAll("@(0x)?[0-9a-f]{3,}", "@$1?").replace(System.getProperty("java.version"), "V");
    }

    static void tries(String what, Does does) {
        try {
            System.out.println(what + ": " + plain(does.it()));
        } catch (Throwable t) {
            System.out.println(what + ": " + plain(t));
        }
    }

    static class Inside {
        static int free() {
            return jdk.internal.misc.Unsafe.getUnsafe().pageSize();
        }

        static Object none() {
            return new jdk.internal.misc.Unsafe[0].length;
        }
    }

    static class Other {
        static Object list() {
            return sun.security.jca.Providers.getProviderList() != null;
        }
    }

    public static void main(String[] args) throws Throwable {
        reflection();
        instructions();
        handles();
        asks();
        layers();
        files();
        traces();
    }

    static void reflection() {
        tries("String.value", () -> {
            var f = String.class.getDeclaredField("value");
            f.setAccessible(true);
            return ((byte[]) f.get("abc")).length;
        });
        tries("ClassLoader.defineClass", () -> {
            var m = ClassLoader.class.getDeclaredMethod("defineClass", byte[].class, int.class, int.class);
            m.setAccessible(true);
            return m.isAccessible();
        });
        tries("trySetAccessible", () -> String.class.getDeclaredField("value").trySetAccessible());
        tries("ArrayList.elementData", () -> {
            java.util.ArrayList.class.getDeclaredField("elementData").setAccessible(true);
            return "opened";
        });
        tries("a public method of a public class", () -> {
            var m = String.class.getMethod("length");
            m.setAccessible(true);
            return m.invoke("abcd");
        });
        tries("a public method of a class inside", () -> {
            var c = List.of(1).getClass();
            return c.getMethod("size").invoke(List.of(1));
        });
        tries("a field without asking", () -> String.class.getDeclaredField("value").get("abc"));
        tries("a class that isn't exported", () -> {
            var c = Class.forName("jdk.internal.misc.VM");
            return c.getMethod("isBooted").invoke(null);
        });
        tries("its own", () -> {
            var f = Integer.class.getDeclaredField("MAX_VALUE");
            return f.get(null);
        });
    }

    static void instructions() {
        tries("Unsafe", Inside::free);
        tries("Unsafe[]", Inside::none);
        tries("Unsafe again", Inside::free);
        tries("Providers", Other::list);
    }

    static void handles() {
        var lookup = MethodHandles.lookup();
        tries("privateLookupIn", () -> MethodHandles.privateLookupIn(String.class, lookup));
        tries("findVirtual inside", () -> lookup.findStatic(Class.forName("jdk.internal.misc.VM"), "isBooted",
            MethodType.methodType(boolean.class)));
        tries("findClass inside", () -> lookup.findClass("jdk.internal.misc.VM"));
        tries("accessClass", () -> lookup.accessClass(Class.forName("sun.security.jca.Providers")));
        tries("unreflect", () -> lookup.unreflect(String.class.getDeclaredMethod("coder")));
        tries("a proxy's", () -> {
            var p = Proxy.newProxyInstance(Main.class.getClassLoader(), new Class<?>[] { Runnable.class }, (a, b, c) -> null);
            var c = p.getClass();
            return c.getName() + " in " + c.getModule() + " " + c.getModule().isExported(c.getPackageName()) + " "
                + c.getModule().isOpen(c.getPackageName(), Main.class.getModule());
        });
        tries("a proxy's for one's own", () -> {
            var p = Proxy.newProxyInstance(Main.class.getClassLoader(), new Class<?>[] { Does.class }, (a, b, c) -> null);
            return p.getClass().getName() + " in " + p.getClass().getModule();
        });
    }

    static void asks() throws Exception {
        var base = Object.class.getModule();
        var own = Main.class.getModule();
        System.out.println(plain(own) + " " + own.getName() + " " + own.isNamed() + " " + own.getLayer() + " " + own.getDescriptor());
        for (var n : List.of("java.lang.Object", "java.util.logging.Logger", "java.sql.Driver", "com.sun.tools.javac.Main",
            "javax.xml.parsers.SAXParser", "[I", "[Ljava.sql.Driver;")) {
            var c = Class.forName(n);
            var l = c.getClassLoader();
            System.out.println(n + " in " + c.getModule() + " of " + (l == null ? null : l.getName()) + " " + c.getPackageName());
        }
        System.out.println(int.class.getModule() + " " + new Main[0].getClass().getModule().equals(own));
        for (var p : List.of("java.lang", "jdk.internal.misc", "jdk.internal.access", "sun.security.jca")) {
            System.out.println(p + " " + base.isExported(p) + base.isExported(p, own) + base.isOpen(p) + base.isOpen(p, own));
        }
        System.out.println(base.canRead(own) + " " + own.canRead(base) + " " + base.getDescriptor().isOpen());
        var boot = ModuleLayer.boot();
        System.out.println(boot.findModule("java.sql").get().getDescriptor().requires().size() + " "
            + boot.findModule("no.such").isPresent() + " " + boot.parents().get(0).modules());
        System.out.println(new TreeSet<>(boot.modules().stream().map(Module::getName).toList()));
        System.out.println(plain(base.getDescriptor().toNameAndVersion()) + " " + Object.class.getPackage() + " "
            + Class.forName("java.sql.Driver").getPackage());
        tries("an export of another's", () -> base.addExports("jdk.internal.access", own));
        tries("a class of a module", () -> Class.forName(boot.findModule("java.sql").get(), "java.sql.Driver"));
        tries("not of that module", () -> Class.forName(boot.findModule("java.sql").get(), "java.lang.Object"));
        tries("by the first loader", () -> Class.forName("java.sql.Driver", false, null));
        tries("by the platform's", () -> Class.forName("Main", false, ClassLoader.getPlatformClassLoader()));
    }

    /// Two modules of the program's own: `two` uses what `one` has, but was made with an export that isn't there.
    static void layers() throws Exception {
        var mods = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI()).resolve("mods");
        var boot = ModuleLayer.boot();
        Configuration all = boot.configuration().resolve(ModuleFinder.of(mods), ModuleFinder.of(), Set.of("one", "two"));
        var controller = ModuleLayer.defineModulesWithOneLoader(all, List.of(boot), Main.class.getClassLoader());
        var layer = controller.layer();
        System.out.println(new TreeSet<>(layer.modules().stream().map(Module::getName).toList()));
        var loader = layer.findLoader("two");
        for (var n : List.of("Shown", "Kept", "Outside")) {
            tries("reads nothing, " + n, () -> {
                ((Runnable) loader.loadClass("two.Asks$" + n).getConstructor().newInstance()).run();
                return "ran";
            });
        }
        // Again, as an instruction that was refused once stays so.
        controller = ModuleLayer.defineModulesWithOneLoader(all, List.of(boot), Main.class.getClassLoader());
        var again = controller.layer();
        controller.addReads(again.findModule("two").get(), again.findModule("one").get());
        for (var n : List.of("Shown", "Kept")) {
            tries("reads, " + n, () -> {
                ((Runnable) again.findLoader("two").loadClass("two.Asks$" + n).getConstructor().newInstance()).run();
                return "ran";
            });
        }
        controller.addExports(again.findModule("one").get(), "one.closed", again.findModule("two").get());
        tries("exports, Kept", () -> {
            ((Runnable) again.findLoader("two").loadClass("two.Asks$Kept").getConstructor().newInstance()).run();
            return "ran";
        });
        var shown = again.findLoader("one").loadClass("one.open.Shown");
        tries("a private field of one", () -> {
            shown.getDeclaredField("secret").setAccessible(true);
            return "opened";
        });
        tries("a cast", () -> beside.Beside.class.cast(shown.getConstructor().newInstance()));
        tries("a cast by an instruction", () -> (beside.Beside) (Object) shown.getConstructor().newInstance());
        tries("a cast of the platform's", () -> (Main) (Object) java.sql.Types.class.cast(null) + "" + (Main) (Object) logger());
    }

    static Object logger() {
        return new java.util.logging.SimpleFormatter();
    }

    static void files() throws Exception {
        for (var n : List.of("java/lang/Object.class", "java/sql/Driver.class", "no/such")) {
            var in = ClassLoader.getSystemResourceAsStream(n);
            System.out.println(n + " " + ClassLoader.getSystemResource(n) + " " + (in == null ? null : in.read()));
        }
        System.out.println(Object.class.getResource("Object.class") + " " + Object.class.getModule()
            .getResourceAsStream("java/lang/Object.class").readNBytes(4)[0]);
    }

    static void traces() {
        try {
            java.util.logging.Level.parse("no");
        } catch (IllegalArgumentException e) {
            for (var t : e.getStackTrace()) {
                System.out.println(plain(t) + " | " + t.getModuleName() + " " + plain(t.getModuleVersion()) + " " + t.getClassLoaderName());
            }
        }
    }
}
