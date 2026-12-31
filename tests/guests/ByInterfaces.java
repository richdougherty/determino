import java.io.*;
import java.lang.reflect.Method;
import java.util.*;

/** What `getMethods` and `getMethod` find of the methods that a class has by its interfaces alone. */
public class ByInterfaces {
    public interface Up { Object valAt(Object k); Object valAt(Object k, Object d); default int twice() { return 2; } }
    public interface Low extends Up { int count(); Object valAt(Object k); }
    public interface One { Object one(); default int same() { return 1; } default int two() { return 1; } }
    public interface Two { Object one(); int same(); default int two() { return 2; } static void fixed() { } }
    public interface Three extends One { default int two() { return 3; } }
    public static class Has { public int count() { return 1; } int valAt(Object k) { return 0; } }

    static class L extends ClassLoader { Class<?> of(byte[] b) { return defineClass(null, b, 0, b.length); } }

    /** A class file without methods. */
    static byte[] file(String name, int flags, String above, String... faces) throws IOException {
        var out = new ByteArrayOutputStream(); var o = new DataOutputStream(out);
        o.writeInt(0xcafebabe); o.writeInt(52); o.writeShort(5 + 2 * faces.length);
        var all = new ArrayList<>(List.of(name, above)); all.addAll(List.of(faces));
        for (int i = 0; i < all.size(); i++) { o.writeByte(1); o.writeUTF(all.get(i)); o.writeByte(7); o.writeShort(2 * i + 1); }
        o.writeShort(flags); o.writeShort(2); o.writeShort(4); o.writeShort(faces.length);
        for (int i = 0; i < faces.length; i++) o.writeShort(6 + 2 * i);
        for (int i = 0; i < 3; i++) o.writeShort(0);
        return out.toByteArray();
    }

    static void shows(Class<?> c) {
        System.out.println(c + ":");
        Arrays.stream(c.getMethods()).filter(m -> m.getDeclaringClass() != Object.class).map(Method::toString).sorted().forEach(m -> System.out.println("  " + m));
        for (String n : new String[] { "count", "twice", "one", "same", "two" }) try { System.out.println("  " + n + ": " + c.getMethod(n)); } catch (NoSuchMethodException e) { System.out.println("  " + e); }
        try { System.out.println("  valAt: " + c.getMethod("valAt", Object.class)); } catch (NoSuchMethodException e) { System.out.println("  " + e); }
        System.out.println("  declared: " + c.getDeclaredMethods().length);
    }

    public static void main(String[] a) throws Exception {
        var l = new L();
        String o = "java/lang/Object", h = "ByInterfaces$Has", low = "ByInterfaces$Low", up = "ByInterfaces$Up";
        shows(l.of(file("Concrete", 0x21, o, low)));
        shows(l.of(file("Below", 0x21, "Concrete")));
        shows(l.of(file("Abstract", 0x421, o, low)));
        shows(l.of(file("Part", 0x21, h, low)));
        shows(l.of(file("Both", 0x21, o, up, low)));
        shows(l.of(file("Again", 0x21, "Concrete", up)));
        String one = "ByInterfaces$One", two = "ByInterfaces$Two", three = "ByInterfaces$Three";
        shows(l.of(file("OneTwo", 0x21, o, one, two)));
        shows(l.of(file("TwoOne", 0x21, o, two, one)));
        shows(l.of(file("ThreeTwo", 0x21, o, three, two)));
        shows(l.of(file("TwoThree", 0x21, o, two, three)));
        shows(l.of(file("Later", 0x21, "OneTwo", three)));
        shows(TreeMap.class);
        shows(AbstractSet.class);
        shows(Thread.State.class);
    }
}
