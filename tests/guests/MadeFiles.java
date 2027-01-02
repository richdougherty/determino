import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Class files that no compiler makes, put together here: what is wrong with each, and where nothing is. */
public class MadeFiles extends ClassLoader {
    /** A file's constants, each there once. */
    static class Pool {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream out = new DataOutputStream(bytes);
        final Map<String, Integer> known = new HashMap<>();
        int count = 1;

        interface Writes { void to(DataOutputStream out) throws IOException; }

        int add(String key, Writes w) throws IOException {
            Integer old = known.get(key);
            if (old != null) return old;
            w.to(out);
            known.put(key, count);
            return count++;
        }

        int utf(String s) throws IOException { return add("utf " + s, o -> { o.writeByte(1); o.writeUTF(s); }); }
        int number(int n) throws IOException { return add("number " + n, o -> { o.writeByte(3); o.writeInt(n); }); }
        int text(int tag, String s) throws IOException { int u = utf(s); return add(tag + " " + u, o -> { o.writeByte(tag); o.writeShort(u); }); }
        int cls(String s) throws IOException { return text(7, s); }
        int str(String s) throws IOException { return text(8, s); }
        int type(String s) throws IOException { return text(16, s); }
        int pair(int tag, int a, int b) throws IOException { return add(tag + ":" + a + ":" + b, o -> { o.writeByte(tag); o.writeShort(a); o.writeShort(b); }); }
        int ref(int tag, String c, String n, String d) throws IOException { return pair(tag, cls(c), pair(12, utf(n), utf(d))); }
        int handle(String c, String n, String d) throws IOException { int r = ref(10, c, n, d); return add("handle " + r, o -> { o.writeByte(15); o.writeByte(6); o.writeShort(r); }); }
    }

    /** A class with one method `m`, and others. */
    static class Made {
        final Pool pool = new Pool();
        final List<Object[]> methods = new ArrayList<>();
        String name = "Made", attribute;
        int version = 52, minor = 0, flags = 0x21, count;
        int[] handler, bootstrap;
        byte[] inside = {};

        void method(int flags, String name, String descriptor, byte... code) { methods.add(new Object[] { flags, name, descriptor, code }); }
        void code(int... code) { method(9, "m", "()V", bytes(code)); }
        /** An instruction with the number of a constant, whose value is dropped. */
        void uses(int op, int i, int... more) {
            int[] all = Arrays.copyOf(new int[] { op, i >> 8, i }, more.length + 3);
            System.arraycopy(more, 0, all, 3, more.length);
            code(all);
        }
        /** One `invokedynamic` with these constants for its bootstrap method. */
        void calls(int handle, String n, String d, int... rest) throws IOException {
            bootstrap = Arrays.copyOf(new int[] { handle, rest.length }, rest.length + 2);
            System.arraycopy(rest, 0, bootstrap, 2, rest.length);
            int i = pool.pair(18, 0, pool.pair(12, pool.utf(n), pool.utf(d)));
            method(9, "m", "()Ljava/lang/Object;", bytes(0xba, i >> 8, i, 0, 0, 0xb0));
        }

        void attribute(DataOutputStream o, String n, byte[] b) throws IOException { o.writeShort(pool.utf(n)); o.writeInt(b.length); o.write(b); }

        byte[] file() throws IOException {
            var rest = new ByteArrayOutputStream();
            var o = new DataOutputStream(rest);
            for (int x : new int[] { flags, pool.cls(name), pool.cls("java/lang/Object"), 0, 0, methods.size() }) o.writeShort(x);
            for (Object[] m : methods) {
                byte[] code = (byte[]) m[3];
                o.writeShort((int) m[0]); o.writeShort(pool.utf((String) m[1])); o.writeShort(pool.utf((String) m[2]));
                o.writeShort(code == null ? 0 : 1);
                if (code == null) continue;
                var c = new ByteArrayOutputStream();
                var d = new DataOutputStream(c);
                d.writeShort(8); d.writeShort(8); d.writeInt(code.length); d.write(code);
                d.writeShort(handler == null ? 0 : 1);
                if (handler != null) for (int x : handler) d.writeShort(x);
                d.writeShort(0);
                attribute(o, "Code", c.toByteArray());
            }
            o.writeShort((attribute == null ? 0 : 1) + (bootstrap == null ? 0 : 1));
            if (attribute != null) attribute(o, attribute, inside);
            if (bootstrap != null) {
                var c = new ByteArrayOutputStream();
                var d = new DataOutputStream(c);
                d.writeShort(1);
                for (int x : bootstrap) d.writeShort(x);
                attribute(o, "BootstrapMethods", c.toByteArray());
            }
            var all = new ByteArrayOutputStream();
            var a = new DataOutputStream(all);
            a.writeInt(0xcafebabe); a.writeShort(minor); a.writeShort(version); a.writeShort(pool.count);
            pool.bytes.writeTo(a); rest.writeTo(a);
            return all.toByteArray();
        }
    }

    interface Makes { void in(Made c) throws IOException; }

    static byte[] bytes(int... b) { byte[] r = new byte[b.length]; for (int i = 0; i < b.length; i++) r[i] = (byte) b[i]; return r; }

    static String said(Throwable t) {
        var all = new StringJoiner(" <- ");
        for (; t != null; t = t.getCause()) all.add(t.getClass().getName() + ": " + String.valueOf(t.getMessage()).lines().findFirst().orElse(""));
        // A console of another character set has another sign for it.
        return all.toString().replace('\u00e9', '?');
    }

    static void tries(String what, Makes makes) throws Exception { tries(what, false, makes); }

    /** `byTheJvm`: put where the class path is, for its loader to find. */
    static void tries(String what, boolean byTheJvm, Makes makes) throws Exception {
        var made = new Made();
        makes.in(made);
        byte[] file = made.file();
        String says;
        try {
            Class<?> c;
            if (byTheJvm) {
                Files.write(Path.of(System.getProperty("java.class.path"), made.name + ".class"), file);
                c = Class.forName(made.name);
            } else {
                c = new MadeFiles().defineClass(made.name, file, 0, file.length);
            }
            if (made.attribute != null) says = "has " + c.getMethods().length + " methods";
            else says = "gave " + c.getMethod("m").invoke(null);
        } catch (java.lang.reflect.InvocationTargetException e) {
            says = said(e.getCause());
        } catch (Throwable t) {
            says = said(t);
        }
        System.out.println(what + ": " + says.replaceAll("0x[0-9a-f]+", "#").replaceAll("Lambda/.*", "Lambda"));
    }

    static final String LOOKUP = "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/";
    static final String SITE = ")Ljava/lang/invoke/CallSite;";

    static int concat(Pool p) throws IOException {
        return p.handle("java/lang/invoke/StringConcatFactory", "makeConcatWithConstants", LOOKUP + "MethodType;Ljava/lang/String;[Ljava/lang/Object;" + SITE);
    }

    static int lambda(Pool p) throws IOException {
        String d = LOOKUP + "MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;" + SITE;
        return p.handle("java/lang/invoke/LambdaMetafactory", "metafactory", d);
    }

    public static void main(String[] a) throws Exception {
        // The constants that a bootstrap method is given.
        tries("a concatenation of a number", c -> c.calls(concat(c.pool), "x", "()Ljava/lang/String;", c.pool.number(7)));
        tries("a concatenation", c -> c.calls(concat(c.pool), "x", "()Ljava/lang/String;", c.pool.str("a\u0002"), c.pool.str("b")));
        tries("a lambda of nothing", c -> c.calls(lambda(c.pool), "run", "()Ljava/lang/Runnable;"));
        tries("a lambda of a number", c -> c.calls(lambda(c.pool), "run", "()Ljava/lang/Runnable;", c.pool.type("()V"), c.pool.number(7), c.pool.type("()V")));

        // Names and descriptors, whoever loads the class.
        for (boolean byTheJvm : new boolean[] { false, true }) {
            String by = byTheJvm ? " by the JVM" : "";
            tries("a descriptor with an odd letter" + by, byTheJvm, c -> { c.name = "OddLetter"; c.code(0xb1); c.method(9, "other", "(\u00e9)V", bytes(0xb1)); });
            tries("a name with a slash" + by, byTheJvm, c -> { c.name = "OddName"; c.code(0xb1); c.method(9, "a/b", "()V", bytes(0xb1)); });
            tries("code of no length" + by, byTheJvm, c -> { c.name = "NoLength"; c.code(); });
        }

        // The form of the file and of code.
        tries("code too long", c -> c.method(9, "m", "()V", new byte[65536]));
        tries("no code", c -> c.method(9, "m", "()V", (byte[]) null));
        tries("a constant that isn't there", c -> c.pool.pair(10, 1, 9999));
        tries("a text that is none", c -> { c.code(0xb1); c.pool.out.write(bytes(1, 0, 1, 0xff)); c.pool.count++; });
        for (int version : new int[] { 49, 52 }) {
            tries(version + ", a switch to a place before its first", c -> { c.version = version; c.code(3, 0xaa, 0, 0, 0, 0, 0, 11, 0, 0, 0, 5, 0, 0, 0, 1, 0xb1, 0xb1); });
            tries(version + ", a switch of very many", c -> { c.version = version; c.code(3, 0xaa, 0, 0, 0, 0, 0, 11, 0, 0, 0, 0, 0x7f, 0xff, 0xff, 0xff, 0xb1, 0xb1); });
            tries(version + ", a switch of less than none", c -> { c.version = version; c.code(3, 0xab, 0, 0, 0, 0, 0, 11, 0xff, 0xff, 0xff, 0xff, 0xb1, 0xb1); });
            tries(version + ", a jump into an instruction", c -> { c.version = version; c.code(0xa7, 0, 4, 0x11, 0, 0xb1); });
            tries(version + ", an instruction cut off", c -> { c.version = version; c.code(0xb1, 0x11, 0); });
            tries(version + ", a handler of nothing", c -> { c.version = version; c.handler = new int[] { 0, 0, 1, 0 }; c.code(0, 0xb1); });
        }

        // Before version 50 no file tells the types at a place: they are found by following the code.
        for (int version : new int[] { 48, 49 }) {
            tries(version + ", nothing to pop", c -> { c.version = version; c.code(0x57, 0xb1); });
            tries(version + ", two heights of the stack", c -> { c.version = version; c.code(3, 0x99, 0, 4, 3, 0xb1); });
            tries(version + ", off the end", c -> { c.version = version; c.code(0); });
            tries(version + ", a number for an object", c -> { c.version = version; c.method(9, "m", "()Ljava/lang/Object;", bytes(3, 0xb0)); });
            tries(version + ", a loop", c -> { c.version = version; c.code(8, 0x3b, 0x84, 0, 0xff, 0x1a, 0x9a, 0xff, 0xfc, 0xb1); });
            // 3: jsr 7; 6: return; 7: store where to go back to; 8: ret
            tries(version + ", a subroutine", c -> { c.version = version; c.code(0xa8, 0, 4, 0xb1, 0x4c, 0xa9, 1); });
            // It is left by a jump, and begun again: n = 3; do { jsr } while; the subroutine: if (--n > 0) again; return
            tries(version + ", a subroutine left by a jump", c -> { c.version = version; c.code(6, 0x3b, 0, 0xa8, 0, 4, 0xb1, 0x4c, 0x84, 0, 0xff, 0x1a, 0x9d, 0xff, 0xf6, 0xa9, 1); });
            tries(version + ", a subroutine in itself", c -> { c.version = version; c.code(0xa8, 0, 4, 0xb1, 0x4c, 0xa8, 0xff, 0xff); });
            // Whoever catches what a store throws finds what was there before it.
            tries(version + ", a store last of what is caught", c -> { c.version = version; c.handler = new int[] { 2, 4, 5, 0 }; c.code(1, 0x4b, 3, 0x3b, 0xb1, 0x57, 0x2a, 0x57, 0xb1); });
            tries(version + ", a store within what is caught", c -> { c.version = version; c.handler = new int[] { 2, 5, 6, 0 }; c.code(1, 0x4b, 3, 0x3b, 0, 0xb1, 0x57, 0x2a, 0x57, 0xb1); });
        }

        // Only who asks for annotations reads them.
        tries("annotations cut off", c -> { c.code(0xb1); c.attribute = "RuntimeVisibleAnnotations"; c.inside = bytes(0, 1, 0); });

        // A class that isn't there is looked for before sizes are looked at, and is called what the instruction calls it.
        tries("a missing class in an array of arrays", c -> { int i = c.pool.cls("[[LMissing;"); c.code(2, 5, 0xc5, i >> 8, i, 2, 0x57, 0xb1); });
        tries("a missing class in an array", c -> { int i = c.pool.cls("LMissing"); c.code(4, 0xbd, i >> 8, i, 0x57, 0xb1); });
        tries("less than none of arrays", c -> { int i = c.pool.cls("[[I"); c.code(5, 2, 0xc5, i >> 8, i, 2, 0x57, 0xb1); });

        // What a call of a method of an interface is made on.
        for (int flags : new int[] { 2, 1 }) {
            tries("an interface's " + (flags == 2 ? "private" : "public") + " method on a String", c -> {
                c.flags = 0x601;
                int i = c.pool.ref(11, "Made", "p", "()V"), s = c.pool.str("x");
                c.method(flags, "p", "()V", bytes(0xb1));
                c.code(0x12, s, 0xb9, i >> 8, i, 1, 0, 0xb1);
            });
        }
        tries("a wrong count of arguments", c -> { int i = c.pool.ref(11, "java/lang/Runnable", "run", "()V"); c.code(1, 0xb9, i >> 8, i, 2, 0, 0xb1); });

        // A plus sign in a name is its own.
        tries("a lambda of A+B", c -> {
            c.name = "A+B";
            int gc = c.pool.handle("java/lang/System", "gc", "()V"), i = c.pool.ref(10, "java/lang/Object", "toString", "()Ljava/lang/String;");
            c.calls(lambda(c.pool), "run", "()Ljava/lang/Runnable;", c.pool.type("()V"), gc, c.pool.type("()V"));
            byte[] code = Arrays.copyOf((byte[]) c.methods.get(0)[3], 9);
            code[5] = (byte) 0xb6; code[6] = (byte) (i >> 8); code[7] = (byte) i; code[8] = (byte) 0xb0;
            c.methods.get(0)[3] = code;
        });

        // A loader's own String stays as it was: only intern() makes one of these the one of its text.
        String asked = new String(new char[] { 'N', 'o', 'n', 'e' }), other = new String(asked);
        boolean isThere = new MadeFiles().findLoadedClass(asked) != null;
        System.out.println("asked for by a String: " + isThere + ", and it is another's: " + (other.intern() == asked));
    }
}
