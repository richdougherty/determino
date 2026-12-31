import java.io.*;
import java.lang.constant.*;
import java.lang.invoke.*;
import java.lang.module.*;
import java.lang.reflect.*;
import java.net.URI;
import java.nio.file.*;
import java.util.*;

/** Reflection and method handles where a class file or a program is at odds with itself. */
public class Described {
    interface R { void apply(); }

    sealed interface Shape permits Round, Gone, Flat {}
    static final class Round implements Shape {}
    static final class Gone implements Shape {}
    static final class Flat implements Shape {}

    static class Hidden {}

    interface Code { Object run() throws Throwable; }

    static void shows(String what, Code c) {
        try {
            System.out.println(what + ": " + c.run());
        } catch (Throwable e) {
            System.out.println(cut(what + ": " + e + (e.getCause() == null ? "" : ", " + e.getCause())));
        }
    }

    /** Reads classes of this program itself, all but those that it is to lack. */
    static class Lacks extends ClassLoader {
        final Set<String> gone;
        Lacks(String... gone) { super(null); this.gone = Set.of(gone); }
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (gone.contains(name)) throw new ClassNotFoundException(name + " is gone");
            try { byte[] b = bytes(name); return defineClass(name, b, 0, b.length); }
            catch (IOException e) { throw new ClassNotFoundException(name, e); }
        }
    }

    static String sorted(Class<?>[] all) {
        return Arrays.stream(all).map(Class::getName).sorted().toList().toString();
    }

    static byte[] bytes(String name) throws IOException {
        try (InputStream in = Described.class.getResourceAsStream("/" + name.replace('.', '/') + ".class")) { return in.readAllBytes(); }
    }

    record Pair(int first, String second) {}

    static void varHandles() {
        VarHandle vh = MethodHandles.arrayElementVarHandle(int[].class);
        R r = vh::get;
        shows("a VarHandle's get", () -> { r.apply(); return "done"; });
        R set = vh::setVolatile, swap = vh::compareAndSet, add = vh::getAndAdd;
        shows("its setVolatile", () -> { set.apply(); return "done"; });
        shows("its compareAndSet", () -> { swap.apply(); return "done"; });
        shows("its getAndAdd", () -> { add.apply(); return "done"; });
        MethodHandle mh = MethodHandles.constant(int.class, 3);
        interface I { int apply() throws Throwable; }
        I i = mh::invokeExact, j = mh::invoke;
        shows("a MethodHandle's invokeExact", () -> i.apply());
        shows("its invoke", () -> j.apply());
    }

    /** The same in a class of another loader, which finds the JDK's by asking. */
    public static class Elsewhere implements Code {
        static int x;

        public Object run() throws Throwable {
            varHandles();
            MethodHandles.Lookup l = MethodHandles.lookup();
            VarHandle v = l.findStaticVarHandle(Elsewhere.class, "x", int.class);
            v.setVolatile(4);
            MethodHandle m = l.findStatic(Math.class, "abs", MethodType.methodType(int.class, int.class));
            return (int) v.getAndAdd(1) + (int) m.invokeExact(-10) + " " + v.compareAndSet(5, 6) + " " + (int) m.invoke((short) -x);
        }
    }

    static void sealed() throws Exception {
        Class<?> shape = new Lacks("Described$Gone").loadClass("Described$Shape");
        shows("permitted", () -> Arrays.toString(shape.getPermittedSubclasses()));
        for (String gone : List.of("Described$Gone", "Described")) {
            Class<?> flat = new Lacks(gone).loadClass("Described$Flat");
            shows("host without " + gone, () -> flat.getNestHost());
            shows("outer without " + gone, () -> flat.getDeclaringClass());
            shows("members without " + gone, () -> sorted(flat.getNestMembers()));
            shows("mate without " + gone, () -> flat.isNestmateOf(flat.getClassLoader().loadClass("Described$Round")));
            shows("classes without " + gone, () -> sorted(flat.getNestHost().getDeclaredClasses()));
        }
        shows("all permitted", () -> Arrays.toString(Shape.class.getPermittedSubclasses()));
    }

    /** With the name of one method changed, so that the record has no accessor for a component. */
    static void records() throws Exception {
        byte[] b = bytes("Described$Pair");
        // The component and the field have the same constant, so all three have the name; the type of it is changed.
        String text = new String(b, "ISO-8859-1");
        byte[] changed = text.replace("()I", "()J").getBytes("ISO-8859-1");
        Class<?> c = new ClassLoader(null) { Class<?> of(byte[] b) { return defineClass("Described$Pair", b, 0, b.length); } }.of(changed);
        shows("components", () -> { StringBuilder s = new StringBuilder(); for (RecordComponent r : c.getRecordComponents()) s.append(r).append(" by ").append(r.getAccessor()).append("; "); return s; });
        shows("components as they are", () -> { StringBuilder s = new StringBuilder(); for (RecordComponent r : Pair.class.getRecordComponents()) s.append(r).append(" by ").append(r.getAccessor()).append("; "); return s; });
    }

    static void hidden() throws Exception {
        Class<?> c = MethodHandles.lookup().defineHiddenClass(bytes("Described$Hidden"), false).lookupClass();
        String cut = c.descriptorString().replaceAll("0x[0-9a-f]+", "N");
        System.out.println(cut + " " + c.describeConstable() + " " + c.arrayType().descriptorString().replaceAll("0x[0-9a-f]+", "N"));
        MethodType t = MethodType.methodType(void.class, c);
        System.out.println(t.toMethodDescriptorString().replaceAll("0x[0-9a-f]+", "N") + " " + t.describeConstable());
        for (String d : List.of(c.descriptorString(), "La.b;", "La/b.c;", "[[La/b.0x1;", "I")) {
            shows("a description", () -> cut(ClassDesc.ofDescriptor(d)));
            shows("a type's", () -> cut(MethodTypeDesc.ofDescriptor("(" + d + ")V")));
            shows("a type", () -> cut(MethodType.fromMethodDescriptorString("(" + d + ")V", Described.class.getClassLoader())));
        }
        shows("by name", () -> cut(ClassDesc.of(c.getName())));
    }

    static String cut(Object o) { return o.toString().replaceAll("0x[0-9a-f]{4,}", "N"); }

    static void layers() throws Exception {
        Path dir = Files.createTempDirectory("layers");
        ModuleDescriptor d = ModuleDescriptor.newModule("m").packages(Set.of("p")).build();
        ModuleFinder f = new ModuleFinder() {
            final ModuleReference r = new ModuleReference(d, null) { public ModuleReader open() { throw new UnsupportedOperationException(); } };
            public Optional<ModuleReference> find(String n) { return n.equals("m") ? Optional.of(r) : Optional.empty(); }
            public Set<ModuleReference> findAll() { return Set.of(r); }
        };
        ModuleLayer boot = ModuleLayer.boot();
        Configuration cf = boot.configuration().resolve(f, ModuleFinder.of(), Set.of("m"));
        class Own extends ClassLoader { Class<?> of(String n, byte[] b) { return defineClass(n, b, 0, b.length); } }
        // An interface p.X without anything in it.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(out);
        o.writeInt(0xcafebabe); o.writeInt(52); o.writeShort(5);
        o.writeByte(1); o.writeUTF("p/X"); o.writeByte(7); o.writeShort(1); o.writeByte(1); o.writeUTF("java/lang/Object"); o.writeByte(7); o.writeShort(3);
        o.writeShort(0x601); o.writeShort(2); o.writeShort(4); for (int i = 0; i < 4; i++) o.writeShort(0);
        Own used = new Own(), twice = new Own();
        System.out.println(used.of("p.X", out.toByteArray()));
        shows("a package of the unnamed module", () -> boot.defineModules(cf, n -> used));
        shows("a new package", () -> boot.defineModules(cf, n -> twice));
        shows("a module that is there", () -> boot.defineModules(cf, n -> twice));
    }

    static void files() throws Exception {
        try (ModuleReader r = ModuleFinder.ofSystem().find("java.base").get().open()) {
            for (String n : List.of("java/lang/Object.class", "java/lang", "java", "/java/lang/Object.class", "java/lang/Object.class/", "java/lang/", "", ".", "./java", "../java.base", "module-info.class", "none", "java//lang")) {
                shows("[" + n + "]", () -> r.find(n) + " " + r.open(n).isPresent() + " " + r.read(n).isPresent());
            }
        }
    }

    public static void main(String[] args) throws Exception {
        varHandles();
        Object other = new Lacks().loadClass("Described$Elsewhere").getConstructor().newInstance();
        shows("in another loader", () -> other.getClass().getMethod("run").invoke(other));
        sealed();
        records();
        hidden();
        layers();
        files();
    }
}
