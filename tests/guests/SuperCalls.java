import java.io.*;
import java.util.*;

/**
 * Calls of `super.m()` that name a class further up than the one above, as code generators write them. The class above may have the
 * method by its interfaces only. javac writes neither those calls nor these interfaces, so the class files are changed here.
 */
public class SuperCalls extends ClassLoader {
    public interface First { default String m() { return "first"; } }
    public interface Second extends First { default String m() { return "second"; } }
    /** In these `w` becomes `m`. */
    public interface Other { default String w() { return "other"; } }
    public interface Without extends First { String w(); }

    public static class A implements First {}
    public static class B extends A implements Second {}
    public static class Two extends A implements Other {}
    public static abstract class Less extends A implements Without {}

    public static class OfSecond extends B { public String t() { return super.m(); } static Class<?> named = A.class; }
    public static class OfTwo extends Two { public String t() { return super.m(); } static Class<?> named = A.class; }
    public static class OfLess extends Less { public String w() { return "own"; } public String t() { return super.m(); } static Class<?> named = A.class; }

    public static void main(String[] args) throws Exception {
        var loader = new SuperCalls();
        for (String name : List.of("OfSecond", "OfTwo", "OfLess")) {
            Object o = loader.loadClass("SuperCalls$" + name).getConstructor().newInstance();
            for (int i = 0; i < 2; i++) {
                try { System.out.println(name + ": " + o.getClass().getMethod("t").invoke(o)); }
                catch (java.lang.reflect.InvocationTargetException e) { System.out.println(name + ": " + e.getCause()); }
            }
        }
    }

    @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (!name.startsWith("SuperCalls$")) return super.loadClass(name, resolve);
        Class<?> c = findLoadedClass(name);
        if (c != null) return c;
        try (var in = SuperCalls.class.getResourceAsStream(name + ".class")) {
            byte[] file = in.readAllBytes();
            changes(file, name.endsWith("Other") || name.endsWith("Without"));
            return defineClass(name, file, 0, file.length);
        } catch (IOException e) {
            throw new ClassNotFoundException(name, e);
        }
    }

    static int two(byte[] b, int at) { return (b[at] & 255) << 8 | b[at + 1] & 255; }

    /** Calls of `m` are of `A`; or the text `w` is `m`. */
    static void changes(byte[] b, boolean renames) {
        int n = two(b, 8), at = 10;
        int[] place = new int[n];
        for (int i = 1; i < n; i++) {
            place[i] = at;
            int tag = b[at];
            if (tag == 1) at += 3 + two(b, at + 1);
            else at += switch (tag) { case 7, 8, 16, 19, 20 -> 3; case 15 -> 4; default -> tag == 5 || tag == 6 ? 9 : 5; };
            if (tag == 5 || tag == 6) i++;
        }
        int a = 0;
        for (int i = 1; i < n; i++) {
            if (renames && place[i] > 0 && text(b, place[i]).equals("w")) b[place[i] + 3] = 'm';
            if (place[i] > 0 && b[place[i]] == 7 && text(b, place[two(b, place[i] + 1)]).equals("SuperCalls$A")) a = i;
        }
        if (a == 0) return;
        for (int i = 1; i < n; i++) {
            if (place[i] == 0 || b[place[i]] != 10) continue;
            int named = place[two(b, place[i] + 3)];
            if (!text(b, place[two(b, named + 1)]).equals("m")) continue;
            b[place[i] + 1] = (byte) (a >> 8);
            b[place[i] + 2] = (byte) a;
        }
    }

    static String text(byte[] b, int at) { return b[at] != 1 ? "" : new String(b, at + 3, two(b, at + 1), java.nio.charset.StandardCharsets.ISO_8859_1); }
}
