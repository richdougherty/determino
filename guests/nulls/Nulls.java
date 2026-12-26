import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** What a JVM says of what was null. Compiled twice: with the names of the locals and without. */
public class Nulls {
    interface Act { Object act() throws Throwable; }
    static class Node { Node next; Node[] many; int[] ints; String text; long wide; static Node none; Object o() { return null; } Node at(int i, String s, Object... o) { return null; } static Node of(String[] s, long l, StringBuilder b, List<String> x) { return null; } private int own() { return 1; } }
    static int count;

    static void says(String what, Act a) {
        try {
            System.out.println(what + ": nothing thrown, " + a.act());
        } catch (Throwable t) {
            System.out.println(what + ": " + (t instanceof NullPointerException ? "" : t.getClass().getName() + " ") + t.getMessage());
        }
    }

    // Each kind of instruction.
    static Object elements(int i, int[] a, long[] l, float[] f, double[] d, Object[] o, byte[] b, char[] c, short[] s, boolean[] z) {
        return switch (i) {
            case 0 -> a[1]; case 1 -> l[1]; case 2 -> f[1]; case 3 -> d[1]; case 4 -> o[1]; case 5 -> b[1]; case 6 -> c[1]; case 7 -> s[1]; case 8 -> z[1];
            case 9 -> a[1] = 1; case 10 -> l[1] = 1; case 11 -> f[1] = 1; case 12 -> d[1] = 1; case 13 -> o[1] = ""; case 14 -> b[1] = 1; case 15 -> c[1] = 1; case 16 -> s[1] = 1; case 17 -> z[1] = true;
            case 18 -> a.length; default -> o.length;
        };
    }
    static Object enter(Object o) { synchronized (o) { return 1; } }
    static Object raise(RuntimeException e) { throw e; }
    static Object unbox(Integer i, Boolean b) { return i == null ? b ? 1 : 2 : i + 1; }

    // Where the null is from.
    static Object chain(Node n) { return n.next.next.next.next.next.text; }
    static Object many(Node[][] n, int i, int j) { return n[i][j + 1].text; }
    static Object indexes(Node[] n, int[] i, int k) { return n[i[i[k]]].many[i[0]].next.text; }
    static Object constants(Object[][] o) { return count == 0 ? o[5][0] : count == 1 ? o[100][0] : o[300][0]; }
    static Object minus(Object[][] o, int i) { return o[i - 1][0]; }
    static Object deep(Node[][][][][][][] n) { return n[0][1][2][3][4][5][6].text; }
    static Object deepIndex(Node n, int[][] i) { return n.many[i[i[0][0]][i[0][1]]].many[0].next; }
    static Object calls(Node n) { return n.at(1, "", 2, 3L).at(2, null).text; }
    static Object longCall(Node n) { Node.of(null, 1L, null, null).wide = 5; return n; }
    static Object cast(Object o) { return ((String) o).length(); }
    static Object choice(Node a, Node b, boolean c) { return (c ? a : b).text; }
    static Object sameChoice(Node a, boolean c) { return (c ? a : a).text; }

    // Parameters and locals.
    static Object stored(Node a, Node b) { a = b; return a.text; }
    static Object storedElsewhere(Node a, boolean c) { if (c) { a = null; count++; } return a.text; }
    static Object storedLater(Node a) { Object r = null; for (int i = 0; i < 2; i++) { r = a.text; a = a.next; } return r; }
    static Object storedInLoopBefore(Node a) { for (int i = 0; i < 2; i++) { if (i == 1) a = null; } return a.text; }
    static Object wideFirst(long l, double d, Node a, int i, Node b) { return i == 0 ? a.text : b.text; }
    Object own(Node a, long l, Node b) { return l == 0 ? a.text : b.text; }
    Object me() { Nulls n = this; n = null; return n.own(null, 0, null); }
    static Object scopes(int i) { { Node first = new Node(); if (i == 0) return first.next.text; } { String second = null; return second.length(); } }
    static Object caught(Node a) { try { return a.text.length(); } catch (NullPointerException e) { return e.getCause().getMessage(); } finally { count++; } }
    static Object inFinally(Node a) { try { count++; } finally { a.next.next = a; } return 1; }
    static Object switched(int i, Node a, Node b) { Node c; switch (i) { case 1: c = a; break; case 7: c = b; break; default: c = null; } return c.text; }
    static Object switchedFar(int i, Node a) { switch (i) { case 1: count++; break; case 700000: a = null; break; default: } return a.text; }
    static Object many64(long a, long b, long c, long d, long e, long f, long g, long h, long i, long j, long k, long l, long m, long n, long o, long p, long q, long r, long s, long t, long u, long v, long w, long x, long y, long z, long aa, long bb, long cc, long dd, long ee, Node at62, Node at63, Node at64, int which) { return which == 0 ? at62.text : which == 1 ? at63.text : at64.text; }
    static Object dups(Node a) { return a.next.ints[count++] += 2; }
    static Object dupsWide(Node a) { return a.next.wide++; }
    static Object assigned(Node a, Node b) { a.next = b.next = null; return 1; }
    static Object assignedTwice(Node a) { Node b; return (b = a.next).text; }

    // Its call of the JDK's factory is changed to one of `Sites` before it is loaded: an invokedynamic that gives null.
    static class Joined { static Node node = null; static Object length(Object o) { return ("(" + o + ")").length(); } static Object text() { return node.text; } }
    public static class Sites {
        public static java.lang.invoke.CallSite makeConcatWithConstants(java.lang.invoke.MethodHandles.Lookup l, String name, java.lang.invoke.MethodType t, String recipe, Object... constants) {
            return new java.lang.invoke.ConstantCallSite(java.lang.invoke.MethodHandles.empty(t));
        }
    }
    static Class<?> joined(boolean hidden) throws Throwable {
        byte[] b; try (var in = Nulls.class.getResourceAsStream("Nulls$Joined.class")) { b = in.readAllBytes(); }
        String s = new String(b, "ISO-8859-1"), from = "java/lang/invoke/StringConcatFactory", to = "Nulls$Sites";
        b = s.replace("\1\0" + (char) from.length() + from, "\1\0" + (char) to.length() + to).getBytes("ISO-8859-1");
        var l = java.lang.invoke.MethodHandles.lookup();
        return hidden ? l.defineHiddenClass(b, true, java.lang.invoke.MethodHandles.Lookup.ClassOption.NESTMATE).lookupClass() : l.defineClass(b);
    }
    static Object of(Class<?> c, String name, Object... with) throws Throwable {
        for (var m : c.getDeclaredMethods()) if (m.getName().equals(name)) try { return m.invoke(null, with); } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
        return "none";
    }

    static class Own extends NullPointerException { Own() { } Own(String s) { super(s); } }
    record Pair(Node a, Integer b) { }
    static <T> T same(T t) { return t; }

    public static void main(String[] args) throws Throwable {
        for (int i = 0; i < 20; i++) { int n = i; says("element " + i, () -> elements(n, null, null, null, null, null, null, null, null, null)); }
        says("enter", () -> enter(null));
        says("throw", () -> raise(null));
        says("throw null", () -> { throw null; });
        says("unbox", () -> unbox(null, null));
        says("private", () -> { Node n = null; return n.own(); });
        says("static", () -> Node.none.text);
        says("static assigned", () -> Node.none.wide = 3);
        says("array's clone", () -> { int[] a = null; return a.clone(); });
        says("array's class", () -> { Object[][] a = {null}; return a[0].getClass(); });

        Node one = new Node(), two = new Node(), three = new Node();
        one.next = two; two.next = three;
        says("chain 1", () -> chain(null));
        says("chain 2", () -> chain(three));
        says("chain 3", () -> chain(two));
        says("chain 4", () -> chain(one));
        Node far = new Node(); far.next = one; Node farther = new Node(); farther.next = far;
        says("chain 5", () -> chain(far));
        says("chain 6", () -> chain(farther));
        says("many", () -> many(new Node[2][3], 1, 1));
        says("many, the array", () -> many(new Node[2][], 1, 1));
        says("indexes", () -> indexes(new Node[3], new int[] {1, 2, 0}, 1));
        says("indexes 2", () -> { Node n = new Node(); return indexes(new Node[] {n, n, n}, new int[] {1, 2, 0}, 1); });
        says("indexes 3", () -> { Node n = new Node(); n.many = new Node[2]; return indexes(new Node[] {n, n, n}, new int[] {1, 2, 0}, 1); });
        for (int i = 0; i < 3; i++) { count = i; says("constant " + i, () -> constants(new Object[400][])); }
        says("minus", () -> minus(new Object[3][], 2));
        Node[][][][][][][] d = new Node[1][2][3][4][5][6][7];
        says("deep", () -> deep(d));
        d[0][1][2][3][4][5] = null; says("deep 6", () -> deep(d));
        d[0][1][2][3][4] = null; says("deep 5", () -> deep(d));
        d[0][1][2][3] = null; says("deep 4", () -> deep(d));
        says("deep index", () -> { Node n = new Node(); n.many = new Node[] {null}; return deepIndex(n, new int[][] {{0, 0}}); });
        says("calls", () -> calls(new Node() { Node at(int i, String s, Object... o) { return i == 1 ? this : null; } }));
        says("calls 1", () -> calls(new Node()));
        says("long call", () -> longCall(null));
        says("cast", () -> cast(null));
        says("choice", () -> choice(null, null, true));
        says("same choice", () -> sameChoice(null, true));

        says("stored", () -> stored(one, null));
        says("stored elsewhere", () -> storedElsewhere(null, false));
        says("stored later", () -> storedLater(null));
        says("stored later 2", () -> storedLater(three));
        says("stored in a loop before", () -> storedInLoopBefore(one));
        says("wide first", () -> wideFirst(1, 2, null, 0, null));
        says("wide first 2", () -> wideFirst(1, 2, null, 1, null));
        says("own", () -> new Nulls().own(null, 0, null));
        says("own 2", () -> new Nulls().own(null, 1, null));
        says("me", () -> new Nulls().me());
        says("scopes", () -> scopes(0));
        says("scopes 2", () -> scopes(1));
        says("caught", () -> caught(null));
        says("finally", () -> inFinally(new Node()));
        says("switched", () -> switched(1, null, null));
        says("switched far", () -> switchedFar(3, null));
        for (int i = 0; i < 3; i++) { int n = i; says("local 6" + (2 + i), () -> many64(0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0, null, null, null, n)); }
        says("dups", () -> dups(one));
        says("dups 2", () -> dups(three));
        says("dups wide", () -> dupsWide(three));
        says("assigned", () -> assigned(null, one));
        says("assigned 2", () -> assigned(one, null));
        says("assigned twice", () -> assignedTwice(new Node()));

        // Made by the program, or by the JDK.
        says("made", () -> { throw new NullPointerException(); });
        says("made with words", () -> { throw new NullPointerException("mine"); });
        says("a class of its own", () -> { throw new Own(); });
        says("a class of its own with words", () -> { throw new Own("mine"); });
        says("made by reflection", () -> { throw NullPointerException.class.getDeclaredConstructor().newInstance(); });
        says("made by a reference", () -> { Supplier<NullPointerException> s = NullPointerException::new; throw s.get(); });
        says("required", () -> Objects.requireNonNull(null));
        says("filled again", () -> { try { return chain(null); } catch (NullPointerException e) { e.fillInStackTrace(); throw e; } });
        says("filled again after it was asked", () -> { try { return chain(null); } catch (NullPointerException e) { e.getMessage(); e.fillInStackTrace(); throw e; } });
        says("made, and filled again", () -> { NullPointerException e = new NullPointerException(); e.fillInStackTrace(); throw e; });
        says("the same text twice", () -> { try { return chain(null); } catch (NullPointerException e) { return e.getMessage() == e.getMessage(); } });
        says("the same words", () -> { try { return chain(null); } catch (NullPointerException e) { return e.getMessage().equals(e.getLocalizedMessage()) + " " + e; } });

        // By what the JVM or the JDK makes.
        says("lambda", () -> { Function<Node, String> f = n -> n.text; return f.apply(null); });
        says("reference", () -> { Function<String, Integer> f = String::length; return f.apply(null); });
        says("reference to something null", () -> { String s = null; Supplier<Integer> f = s::length; return f.get(); });
        says("a function that is null", () -> { Function<Node, String> f = null; return f.apply(null); });
        says("a record's", () -> new Pair(null, null).b() + 1);
        says("a record's 2", () -> new Pair(null, null).a().text);
        says("generic", () -> same((String) null).length());
        says("switch on a text", () -> { String s = null; switch (s) { case "a": return 1; default: return 2; } });
        says("switch on an enum", () -> { Thread.State s = null; switch (s) { case NEW: return 1; default: return 2; } });
        says("for", () -> { List<String> l = null; for (String s : l) return s; return 0; });
        says("for an array", () -> { String[] l = null; for (String s : l) return s; return 0; });
        says("invoked", () -> String.class.getMethod("length").invoke(null));
        says("a field got", () -> { var f = Node.class.getDeclaredField("text"); return f.get(null); });
        says("a future's", () -> { try { return CompletableFuture.supplyAsync(() -> chain(null)).get(); } catch (ExecutionException e) { return e.getMessage(); } });
        says("map", () -> new TreeMap<String, String>().put(null, ""));
        says("concurrent map", () -> new ConcurrentHashMap<String, String>().put("a", null));
        says("array deque", () -> new ArrayDeque<String>().add(null));
        says("list", () -> List.of(1, null));
        says("text", () -> "a".compareTo(null));
        says("text 2", () -> "a".concat(null));
        says("text 3", () -> new String((char[]) null));
        says("integer", () -> Integer.valueOf(1).compareTo(null));
        says("copy", () -> { System.arraycopy(null, 0, new int[1], 0, 1); return 0; });
        says("handle", () -> { java.lang.invoke.MethodHandle h = null; return h.invoke(); });
        says("wait", () -> { Object o = null; o.wait(); return 0; });
        says("resources", () -> { try (AutoCloseable c = null) { return c.hashCode(); } });
        Class<?> k = joined(false), hidden = joined(true);
        says("an invokedynamic's", () -> of(k, "length", 1));
        says("a hidden class's", () -> of(hidden, "text"));
        Thread t = new Thread(() -> chain(one));
        t.setUncaughtExceptionHandler((x, e) -> System.out.println(e));
        t.start(); t.join();
        chain(three);
    }
}
