package examples.jdk;

import java.io.*;
import java.lang.invoke.*;
import java.lang.reflect.*;
import java.math.*;
import java.util.*;
import java.util.function.*;
import java.util.stream.*;

/** One probe per run: {@code args[0]} names it. Prints {@code name=value} or {@code name=THREW Type: message}. */
public class LangProbes {
    interface C { Object call() throws Exception; }

    static String tidy(String m) {
        String s = m.replace('\n', '|').replaceAll("0x[0-9a-f]+", "0xH").replaceAll("@[0-9a-f]+", "@H");
        return s.substring(0, Math.min(600, s.length()));
    }

    static void p(String name, C c) throws Exception {
        try {
            System.out.println(name + "=" + tidy(String.valueOf(c.call())));
        } catch (Throwable t) {
            String m = String.valueOf(t.getMessage());
            System.out.println(name + "=THREW " + t.getClass().getSimpleName() + (m == null || m.isBlank() ? "" : ": " + tidy(m)));
        }
    }

    static String r(C c) throws Exception {
        try {
            return String.valueOf(c.call());
        } catch (Throwable t) {
            return "THREW " + t.getClass().getSimpleName();
        }
    }

    sealed interface Shape permits Circle, Sq {}
    record Circle(double r) implements Shape {}
    record Sq(double s) implements Shape {}
    enum E { A, B, C }
    record Pt(int x, int y) {}

    public static void main(String[] a) throws Exception {
        switch (a[0]) {
            case "lang.record" -> p("record", () -> {
                Pt pt = new Pt(1, 2);
                return pt.equals(new Pt(1, 2)) + " " + pt.hashCode() + " " + pt + " comps=" + Pt.class.getRecordComponents().length + " isRecord=" + Pt.class.isRecord();
            });
            case "lang.recordPattern" -> p("recordPattern", () -> {
                Object o = new Pt(3, 4);
                if (o instanceof Pt(int x, int y) && x + y == 7) return "nested " + x + "," + y;
                return "no";
            });
            case "lang.sealedSwitch" -> p("sealedSwitch", () -> {
                StringBuilder sb = new StringBuilder();
                for (Shape s : List.of(new Circle(1), new Sq(2))) {
                    sb.append(switch (s) {
                        case Circle c when c.r() > 0 -> "circle" + c.r();
                        case Sq(double side) -> "square" + side;
                        default -> "other";
                    }).append(' ');
                }
                return sb + "null:" + switch ((Shape) null) { case null -> "isNull"; default -> "no"; };
            });
            case "lang.enumSwitch" -> p("enumSwitch", () -> {
                StringBuilder sb = new StringBuilder();
                for (E e : E.values()) sb.append(switch (e) { case A -> "a"; case B -> "b"; case C -> "c"; });
                return sb + " " + Enum.valueOf(E.class, "B") + " " + E.valueOf("C") + " ordinal=" + E.B.ordinal() + " name=" + E.C.name() + " cmp=" + E.A.compareTo(E.B);
            });
            case "lang.strings" -> p("strings", () -> {
                String t = """
                    hello
                    world
                    """;
                return t.strip() + "|" + String.format("%d %s %05.1f", 42, "x", 3.14159) + "|" + "AbC".repeat(3) + "|" + "a,b,,c".lines().count()
                        + "|" + String.join("-", "x", "y") + "|" + "  hi ".strip() + "|" + "abc".toUpperCase(Locale.ROOT) + "|" + java.text.Normalizer.normalize("e" + (char) 0x301, java.text.Normalizer.Form.NFC).equals(String.valueOf((char) 0xe9))
                        + "|" + "x".concat("y") + "|" + ("a" + 1 + 2.0 + null + true) + "|" + "Hello".transform(String::toLowerCase) + "|" + "a1b2".replaceAll("[0-9]", "#")
                        + "|" + "abc".indexOf('b') + "|" + "abc".compareTo("abd") + "|" + "abc".chars().sum() + "|" + "Hello W".split(" ").length + "|" + "a\tb".replace('\t', ' ')
                        + "|" + "Hello".lastIndexOf("l") + "|" + "Hello".substring(2) + "|" + "".isEmpty() + "|" + "x".codePointAt(0) + "|" + "Hello".startsWith("He")
                        + "|" + Character.isEmoji(0x1F600) + "|" + Character.getName(0x1F600) + "|" + Character.UnicodeScript.of('\u03bb') + "|" + ((int) '\u03a9')
                        + "|" + Character.forDigit(12, 16) + "|" + Character.toLowerCase('\u039b') + "|" + Character.MAX_RADIX + "|" + "Hello".hashCode() + "|" + ("ab".intern() == "ab");
            });
            case "lang.math" -> p("math", () -> Math.addExact(1, 2) + "|" + r(() -> Math.subtractExact(Integer.MIN_VALUE, 1)) + "|" + Math.floorDiv(-7, 2) + "|" + Math.floorMod(-7, 2)
                    + "|" + StrictMath.sin(0.5) + "|" + Math.pow(2, 10) + "|" + Math.cbrt(27.0) + "|" + Math.log(Math.E) + "|" + Math.hypot(3, 4) + "|" + Math.signum(-0.0) + "|" + Math.rint(2.5)
                    + "|" + Math.round(2.5) + "|" + Math.toIntExact(5L) + "|" + Math.multiplyHigh(1L, 2L) + "|" + Math.fma(2, 3, 4) + "|" + Math.random() + "|" + Integer.parseInt("-ff", 16)
                    + "|" + Integer.toBinaryString(10) + "|" + Long.toHexString(-1L) + "|" + Double.toHexString(0.5) + "|" + Float.floatToIntBits(1f) + "|" + Long.compareUnsigned(1, -1L)
                    + "|" + Integer.divideUnsigned(7, 2) + "|" + Integer.numberOfLeadingZeros(1) + "|" + Long.bitCount(-1L) + "|" + Integer.rotateLeft(1, 3) + "|" + Double.isFinite(1.0 / 0)
                    + "|" + Math.getExponent(8.0) + "|" + Math.nextDown(1.0) + "|" + Math.decrementExact(0) + "|" + Math.negateExact(Integer.MIN_VALUE + 1) + "|" + Math.abs(Integer.MIN_VALUE)
                    + "|" + Math.toRadians(180) + "|" + Math.toDegrees(Math.PI) + "|" + Math.atan2(1, 1) + "|" + Math.cosh(0) + "|" + Math.expm1(0) + "|" + Math.log1p(0) + "|" + (int) Math.signum(0.0));
            case "lang.objects" -> p("objects", () -> Objects.hash("a", 1, null) + "|" + Objects.equals(null, null) + "|" + Objects.requireNonNull("x", "msg") + "|" + r(() -> Objects.requireNonNull(null))
                    + "|" + Objects.requireNonNullElse(null, "d") + "|" + Objects.toString(null, "n") + "|" + Objects.hashCode(null) + "|" + Objects.isNull(null) + "|" + Objects.checkFromIndexSize(0, 2, 3)
                    + "|" + r(() -> Objects.checkFromIndexSize(0, 4, 3)) + "|" + Objects.toString(1) + "|" + Objects.requireNonNullElseGet(null, () -> "g") + "|" + Integer.hashCode(7)
                    + "|" + Boolean.parseBoolean("true") + "|" + Integer.compare(1, 2) + "|" + Integer.signum(-5) + "|" + Integer.sum(2, 3) + "|" + Integer.max(2, 3) + "|" + Integer.bitCount(7)
                    + "|" + Integer.valueOf(1000).equals(Integer.valueOf(1000)) + "|" + Double.parseDouble("1.5") + "|" + Long.compare(1L, 2L) + "|" + Long.parseLong("ff", 16)
                    + "|" + Character.isDigit('7') + "|" + Character.getNumericValue('a') + "|" + Character.isLetter('\u00e9') + "|" + Character.isWhitespace(' ')
                    + "|" + Character.toTitleCase('a') + "|" + Integer.valueOf(1000).intValue() + "|" + Integer.parseInt("10", 2) + "|" + Long.toString(5L) + "|" + Double.toString(1.25)
                    + "|" + Boolean.toString(true) + "|" + Integer.toUnsignedString(-1) + "|" + Long.toUnsignedString(-1L) + "|" + Integer.remainderUnsigned(7, 2));
            case "lang.threadApi" -> p("threadApi", () -> Thread.currentThread().getName() + "|" + (Thread.currentThread().getId() > 0) + "|" + Thread.currentThread().getState()
                    + "|" + Thread.activeCount() + "|" + Thread.holdsLock(new Object()) + "|" + Thread.currentThread().isDaemon() + "|" + Thread.currentThread().isAlive()
                    + "|" + Thread.currentThread().getPriority() + "|" + (Thread.currentThread().getThreadGroup() != null) + "|" + (Thread.currentThread().getContextClassLoader() != null)
                    + "|" + (Thread.currentThread().getStackTrace().length > 0) + "|" + (Thread.getAllStackTraces().size() > 0) + "|" + Thread.currentThread().isVirtual()
                    + "|" + (Thread.currentThread().threadId() > 0) + "|" + r(() -> Thread.currentThread().getUncaughtExceptionHandler()) + "|" + (Thread.currentThread().getName().length() > 0)
                    + "|" + (Thread.State.RUNNABLE == Thread.currentThread().getState()));
            case "lang.classApi" -> p("classApi", () -> String.class.getName() + "|" + String.class.getSimpleName() + "|" + String.class.isArray() + "|" + int[].class.isArray()
                    + "|" + (int[].class.getComponentType() == int.class) + "|" + String.class.getSuperclass() + "|" + String.class.isInterface() + "|" + String.class.isInstance("x")
                    + "|" + String.class.cast("y") + "|" + String.class.isAssignableFrom(CharSequence.class) + "|" + CharSequence.class.isAssignableFrom(String.class)
                    + "|" + String.class.getModifiers() + "|" + String.class.desiredAssertionStatus() + "|" + LangProbes.class.getClassLoader().getClass().getName() + "|" + String.class.toGenericString()
                    + "|" + String.class.arrayType().getSimpleName() + "|" + Class.forName("java.lang.String").getName() + "|" + r(() -> Class.forName("no.Such"))
                    + "|" + String.class.getNestHost() + "|" + List.of(1).getClass().getName().startsWith("java.util.ImmutableCollections") + "|" + LangProbes.class.getPackageName()
                    + "|" + LangProbes.class.isSealed() + "|" + Shape.class.isSealed() + "|" + Shape.class.getPermittedSubclasses().length + "|" + LangProbes.class.isRecord() + "|" + Pt.class.isRecord());
            case "lang.assertions" -> p("assertions", () -> {
                boolean enabled = false;
                assert enabled = true;
                return "enabled=" + enabled;
            });
            case "lang.exceptions" -> p("exceptions", () -> {
                try (AutoCloseable a1 = () -> { throw new IllegalStateException("close1"); }; AutoCloseable a2 = () -> { throw new IllegalStateException("close2"); }) {
                    throw new IllegalArgumentException("body");
                } catch (IllegalArgumentException e) {
                    return e.getMessage() + " supp=" + e.getSuppressed().length + "/" + e.getSuppressed()[0].getMessage() + "|" + e.getStackTrace()[0].getMethodName() + "|" + r(() -> { throw new ArithmeticException("div"); });
                }
            });
            case "lang.stackWalker" -> p("stackWalker", () -> StackWalker.getInstance().walk(s -> s.limit(3).map(f -> f.getMethodName()).collect(Collectors.joining(",")))
                    + "|" + StackWalker.getInstance(Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE), 4).getCallerClass().getSimpleName());
            case "lang.proxy" -> p("proxy", () -> {
                Function<String, String> f = (Function<String, String>) Proxy.newProxyInstance(LangProbes.class.getClassLoader(), new Class<?>[] {Function.class}, (px, m, as) -> "proxied:" + m.getName() + as[0]);
                return f.apply("in") + "|" + f.getClass().getName().contains("$Proxy") + "|" + Proxy.isProxyClass(f.getClass());
            });
            case "lang.runtime" -> p("runtime", () -> Runtime.version().feature() + "|" + (Runtime.getRuntime().availableProcessors() > 0) + "|" + (ProcessHandle.current().pid() > 0)
                    + "|" + System.getProperty("java.version") + "|" + (System.getProperties().get("java.home") != null) + "|" + r(() -> new File(System.getProperty("java.home")).getName())
                    + "|" + System.lineSeparator().equals("\n") + "|" + System.getProperty("path.separator") + "|" + (Runtime.getRuntime().maxMemory() > 0)
                    + "|" + (Runtime.getRuntime().totalMemory() > 0) + "|" + (Runtime.getRuntime().freeMemory() > 0) + "|" + Runtime.getRuntime().version());
            case "lang.systemIo" -> p("systemIo", () -> {
                PrintStream old = System.out;
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                System.setOut(new PrintStream(bos, true));
                System.out.println("redirected");
                System.setOut(old);
                int got = -1;
                InputStream in = System.in;
                if (in != null) { try { got = in.read(); } catch (Exception e) { got = -2; } }
                return bos.toString().trim() + "|stdin=" + got + "|console=" + (System.console() == null ? "null" : "present");
            });
            case "lang.serialization" -> p("serialization", () -> {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try (ObjectOutputStream o = new ObjectOutputStream(bos)) { o.writeObject(new Node()); o.writeObject("s"); o.writeObject(new int[] {1, 2}); o.writeObject(List.of(1, 2)); }
                try (ObjectInputStream i = new ObjectInputStream(new ByteArrayInputStream(bos.toByteArray()))) {
                    Node b = (Node) i.readObject();
                    return b.v + " self=" + (b.n == b) + " transient=" + b.t + " next=" + i.readObject() + " arr=" + Arrays.toString((int[]) i.readObject()) + " list=" + i.readObject() + " svuid=" + (ObjectStreamClass.lookup(Node.class).getSerialVersionUID() == 1L);
                }
            });
            case "lang.serializationLambda" -> p("serializationLambda", () -> {
                Comparator<String> cmp = Comparator.reverseOrder();
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try (ObjectOutputStream o = new ObjectOutputStream(bos)) { o.writeObject(cmp); }
                try (ObjectInputStream i = new ObjectInputStream(new ByteArrayInputStream(bos.toByteArray()))) { Comparator<String> back = (Comparator<String>) i.readObject(); return "ok " + back.compare("b", "a"); }
            });
            case "lang.externalizable" -> p("externalizable", () -> {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try (ObjectOutputStream o = new ObjectOutputStream(bos)) { o.writeObject(new Ext()); }
                try (ObjectInputStream i = new ObjectInputStream(new ByteArrayInputStream(bos.toByteArray()))) { return ((Ext) i.readObject()).s; }
            });
            case "lang.jni" -> p("jni", () -> r(() -> new Native().f()));
            case "lang.foreign" -> p("foreign", () -> r(() -> Class.forName("java.lang.foreign.Linker").getMethod("nativeLinker").invoke(null)));
            case "lang.loadLibrary" -> p("loadLibrary", () -> r(() -> { System.loadLibrary("nope"); return "loaded"; }));
            case "lang.clone" -> p("clone", () -> { int[] x = {1, 2}; int[] y = x.clone(); y[0] = 9; return Arrays.toString(x) + (x != y); });
            case "lang.inheritable" -> p("inheritable", () -> {
                InheritableThreadLocal<String> t = new InheritableThreadLocal<>() { protected String childValue(String parent) { return parent + "!"; } };
                t.set("v");
                String[] got = {null};
                Thread c = new Thread(() -> got[0] = t.get());
                c.start();
                c.join();
                return got[0] + "|" + new ThreadLocal<>().withInitial(() -> "init").get();
            });
            case "lang.platformBuilder" -> p("platformBuilder", () -> { Thread t = Thread.ofPlatform().daemon().name("built", 0).unstarted(() -> {}); return t.getName() + "|" + t.isDaemon(); });
            case "lang.identityHash" -> p("identityHash", () -> { Object o = new Object(); return System.identityHashCode(o) == System.identityHashCode(o); });
            case "lang.stringBuffer" -> p("stringBuffer", () -> { StringBuffer sb = new StringBuffer("a"); sb.reverse(); sb.append("b"); sb.insert(0, "c"); return sb + "|" + sb.capacity() + "|" + sb.indexOf("b"); });
            case "lang.throwable" -> p("throwable", () -> { try { throw new Exception("x"); } catch (Exception e) { return e.fillInStackTrace().getStackTrace().length + "|" + e.getCause() + "|" + e.initCause(new RuntimeException("c")).getCause().getMessage() + "|" + e.getLocalizedMessage(); } });
            default -> System.out.println("unknown probe " + a[0]);
        }
    }

    static class Node implements Serializable {
        static final long serialVersionUID = 1L;
        transient int t = 9;
        int v = 1;
        Node n;
        Node() { n = this; }
        private void writeObject(ObjectOutputStream o) throws IOException { o.defaultWriteObject(); o.writeInt(77); }
        private void readObject(ObjectInputStream i) throws IOException, ClassNotFoundException { i.defaultReadObject(); if (i.readInt() != 77) throw new IOException("bad"); }
    }

    static class Ext implements Externalizable {
        String s = "x";
        public Ext() {}
        public void writeExternal(ObjectOutput o) throws IOException { o.writeUTF("E:" + s); }
        public void readExternal(ObjectInput i) throws IOException { s = i.readUTF(); }
    }

    static class Native { native int f(); }
}
