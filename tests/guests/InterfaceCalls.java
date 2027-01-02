import java.io.*;
import java.util.*;

/**
 * Direct calls in an interface's own code on an object that isn't of the interface, as hand-written bytecode can make them: the
 * verifier takes any object for an interface's. javac writes a cast first, which is taken out of the class files here, and in `K`
 * the calls through the interface become direct ones.
 */
public class InterfaceCalls extends ClassLoader {
    public interface I { default String m() { return "I"; } }
    public interface K extends I {
        private String p() { return "private"; }
        static String ofI(Object o) { return ((K) o).m(); }
        static String own(Object o) { return ((K) o).p(); }
    }
    public interface L extends I {
        private String p() { return "private"; }
        static String byInterface(Object o) { return ((L) o).p(); }
    }
    public static class OfI implements I {}
    public static class OfK implements K {}
    public static class OfL implements L {}

    public static void main(String[] args) throws Exception {
        var loader = new InterfaceCalls();
        for (String call : List.of("K.ofI", "K.own", "L.byInterface")) {
            var method = loader.loadClass("InterfaceCalls$" + call.charAt(0)).getMethod(call.substring(2), Object.class);
            for (String on : List.of("InterfaceCalls$OfK", "InterfaceCalls$OfL", "InterfaceCalls$OfI", "java.lang.Object")) {
                Object o = loader.loadClass(on).getConstructor().newInstance();
                for (int i = 0; i < 2; i++) {
                    try { System.out.println(call + " on " + on + ": " + method.invoke(null, o)); }
                    catch (java.lang.reflect.InvocationTargetException e) { System.out.println(call + " on " + on + ": " + e.getCause()); }
                }
            }
        }
    }

    @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (!name.startsWith("InterfaceCalls$")) return super.loadClass(name, resolve);
        Class<?> c = findLoadedClass(name);
        if (c != null) return c;
        try (var in = InterfaceCalls.class.getResourceAsStream(name + ".class")) {
            byte[] file = in.readAllBytes();
            if (name.endsWith("$K") || name.endsWith("$L")) changes(file, name.endsWith("$K"));
            return defineClass(name, file, 0, file.length);
        } catch (IOException e) {
            throw new ClassNotFoundException(name, e);
        }
    }

    static int two(byte[] b, int at) { return (b[at] & 255) << 8 | b[at + 1] & 255; }

    /** Each `checkcast` becomes three `nop`s, and if `direct`, each `invokeinterface` an `invokespecial` and two `nop`s. */
    static void changes(byte[] b, boolean direct) {
        int n = two(b, 8), at = 10;
        int[] tags = new int[n];
        for (int i = 1; i < n; i++) {
            int tag = tags[i] = b[at];
            if (tag == 1) at += 3 + two(b, at + 1);
            else at += switch (tag) { case 7, 8, 16, 19, 20 -> 3; case 15 -> 4; default -> tag == 5 || tag == 6 ? 9 : 5; };
            if (tag == 5 || tag == 6) i++;
        }
        for (; at + 4 < b.length; at++) {
            int named = two(b, at + 1);
            if (named == 0 || named >= n) continue;
            if ((b[at] & 255) == 0xc0 && tags[named] == 7 && (b[at + 3] & 255) >= 0xb7) b[at] = b[at + 1] = b[at + 2] = 0;
            if (direct && (b[at] & 255) == 0xb9 && tags[named] == 11 && b[at + 3] == 1 && b[at + 4] == 0) { b[at] = (byte) 0xb7; b[at + 3] = 0; }
        }
    }
}
