package probe.grid;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * VarHandles, by one thread: each type of variable by calls whose own types are the variable's, need a conversion, or
 * cannot be converted, with a handle that converts and with one that wants the types exactly. The conditions are from
 * the javadoc of java.lang.invoke.VarHandle ("Compile-time and run-time type") and MethodHandle.asType.
 */
public class Handles {
    static class P { int i = 5; long j = 5; double d = 5; float f = 5; byte b = 5; char c = 'c'; short s = 5; boolean z = true; Object o = "o"; String t = "t"; final int fin = 3; static int st = 7; Integer box = 9; }
    interface C { Object run(VarHandle h, P p) throws Throwable; }
    private static StringBuilder out;

    private static void line(String n, VarHandle h, C c) {
        String s;
        P.st = 7;
        try { Object o = c.run(h, new P()); s = o == null ? "null" : o.getClass().getSimpleName() + " " + o; } catch (Throwable e) { s = e.getClass().getName() + ": " + e.getMessage(); }
        out.append(n).append(" -> ").append(s).append('\n');
    }
    public static Object run(String part) throws Throwable {
        out = new StringBuilder();
        var l = MethodHandles.lookup();
        Map<String, Class<?>> fs = new LinkedHashMap<>();
        fs.put("i", int.class); fs.put("j", long.class); fs.put("d", double.class); fs.put("f", float.class); fs.put("b", byte.class); fs.put("c", char.class); fs.put("s", short.class); fs.put("z", boolean.class); fs.put("o", Object.class); fs.put("t", String.class); fs.put("fin", int.class); fs.put("box", Integer.class);
        for (var e : fs.entrySet()) for (int exact = 0; exact < 2; exact++) {
            VarHandle h = l.findVarHandle(P.class, e.getKey(), e.getValue());
            if (exact == 1) h = h.withInvokeExactBehavior();
            String n = e.getKey() + (exact == 1 ? " exactly" : "") + ", ";
            line(n + "Object get", h, (v, p) -> v.get(p));
            line(n + "Object get of an Object", h, (v, p) -> v.get((Object) p));
            line(n + "get of another", h, (v, p) -> v.get((Object) "x"));
            line(n + "get of null", h, (v, p) -> v.get((P) null));
            line(n + "int get", h, (v, p) -> (int) v.get(p));
            line(n + "long get", h, (v, p) -> (long) v.getVolatile(p));
            line(n + "double get", h, (v, p) -> (double) v.getAcquire(p));
            line(n + "byte get", h, (v, p) -> (byte) v.getOpaque(p));
            line(n + "boolean get", h, (v, p) -> (boolean) v.get(p));
            line(n + "String get", h, (v, p) -> (String) v.get(p));
            line(n + "Integer get", h, (v, p) -> (Integer) v.get(p));
            line(n + "Long get", h, (v, p) -> (Long) v.get(p));
            line(n + "get and drop", h, (v, p) -> { v.get(p); return "dropped"; });
            line(n + "set int", h, (v, p) -> { v.set(p, 3); return v.get(p); });
            line(n + "set byte", h, (v, p) -> { v.setVolatile(p, (byte) 3); return v.get(p); });
            line(n + "set char", h, (v, p) -> { v.setRelease(p, 'x'); return v.get(p); });
            line(n + "set long", h, (v, p) -> { v.setOpaque(p, 3L); return v.get(p); });
            line(n + "set Integer", h, (v, p) -> { v.set(p, (Integer) 3); return v.get(p); });
            line(n + "set Object that is an Integer", h, (v, p) -> { v.set(p, (Object) (Integer) 3); return v.get(p); });
            line(n + "set String", h, (v, p) -> { v.set(p, "s"); return v.get(p); });
            line(n + "set Object that is a String", h, (v, p) -> { v.set(p, (Object) "s"); return v.get(p); });
            line(n + "set null", h, (v, p) -> { v.set(p, null); return v.get(p); });
            line(n + "set boolean", h, (v, p) -> { v.set(p, false); return v.get(p); });
            line(n + "getAndAdd int", h, (v, p) -> v.getAndAdd(p, 1) + " " + v.get(p));
            line(n + "getAndAdd exact int", h, (v, p) -> (int) v.getAndAdd(p, 1));
            line(n + "getAndAdd long", h, (v, p) -> (long) v.getAndAdd(p, 1L));
            line(n + "getAndSet int", h, (v, p) -> v.getAndSet(p, 1) + " " + v.get(p));
            line(n + "getAndBitwiseOr int", h, (v, p) -> v.getAndBitwiseOr(p, 8) + " " + v.get(p));
            line(n + "getAndBitwiseXor boolean", h, (v, p) -> v.getAndBitwiseXor(p, true) + " " + v.get(p));
            line(n + "compareAndSet int", h, (v, p) -> v.compareAndSet(p, 5, 6) + " " + v.get(p));
            line(n + "compareAndSet String", h, (v, p) -> v.compareAndSet(p, "t", "u") + " " + v.get(p));
            line(n + "compareAndSet boxed", h, (v, p) -> v.compareAndSet(p, (Object) 5, (Object) 6) + " " + v.get(p));
            line(n + "compareAndSet, its answer dropped", h, (v, p) -> { v.compareAndSet(p, 5, 6); return v.get(p); });
            line(n + "compareAndSet, its answer an Object", h, (v, p) -> (Object) v.compareAndSet(p, 5, 6));
            line(n + "compareAndExchange", h, (v, p) -> v.compareAndExchange(p, 5, 6) + " " + v.get(p));
            line(n + "too few", h, (v, p) -> { v.set(p); return 1; });
            line(n + "too many", h, (v, p) -> v.get(p, 1));
            line(n + "nothing", h, (v, p) -> v.get());
            line(n + "how", h, (v, p) -> v.hasInvokeExactBehavior() + " " + v.varType() + " " + v.coordinateTypes() + " " + v);
        }
        VarHandle st = l.findStaticVarHandle(P.class, "st", int.class);
        line("static, Object get", st, (v, p) -> v.get());
        line("static, set byte", st, (v, p) -> { v.set((byte) 1); return P.st; });
        line("static, too many", st, (v, p) -> v.get(p));
        line("static, add", st, (v, p) -> v.getAndAdd(1));
        VarHandle a = MethodHandles.arrayElementVarHandle(String[].class), ai = MethodHandles.arrayElementVarHandle(int[].class);
        line("array, get", a, (v, p) -> v.get(new String[] {"a"}, 0));
        line("array, get of an Object[]", a, (v, p) -> v.get((Object[]) new String[] {"a"}, 0));
        line("array, get of what isn't one", a, (v, p) -> v.get(new Object[] {"a"}, 0));
        line("array, index boxed", a, (v, p) -> v.get(new String[] {"a"}, (Integer) 0));
        line("array, index a byte", a, (v, p) -> v.get(new String[] {"a"}, (byte) 0));
        line("array, index a long", a, (v, p) -> v.get(new String[] {"a"}, 0L));
        line("array, index 1", a, (v, p) -> v.get(new String[] {"a"}, 1));
        line("array, null", a, (v, p) -> v.get((String[]) null, 1));
        VarHandle objects = MethodHandles.arrayElementVarHandle(Object[].class);
        Map<String, C> stores = new LinkedHashMap<>();
        String[] into = {"a"};
        stores.put("set", (v, p) -> {
            v.set((Object[]) into, 0, (Object) 5);
            return into[0];
        });
        stores.put("setVolatile", (v, p) -> {
            v.setVolatile((Object[]) into, 0, (Object) 5);
            return into[0];
        });
        stores.put("setRelease", (v, p) -> {
            v.setRelease((Object[]) into, 0, (Object) 5);
            return into[0];
        });
        stores.put("getAndSet", (v, p) -> v.getAndSet((Object[]) into, 0, (Object) 5));
        stores.put("compareAndSet of another", (v, p) -> v.compareAndSet((Object[]) into, 0, (Object) "x", (Object) 5));
        stores.put("compareAndSet from what can't be there", (v, p) -> v.compareAndSet((Object[]) into, 0, (Object) 5, (Object) "x"));
        stores.put("compareAndExchange", (v, p) -> v.compareAndExchange((Object[]) into, 0, (Object) "x", (Object) 5));
        stores.put("set out of bounds", (v, p) -> {
            v.set((Object[]) into, 1, (Object) 5);
            return into[0];
        });
        stores.put("set null", (v, p) -> {
            v.set((Object[]) into, 0, null);
            return into[0];
        });
        for (var e : stores.entrySet()) {
            line("an Integer into a String[], " + e.getKey(), objects, e.getValue());
        }
        line("int[], Object", ai, (v, p) -> v.get(new int[] {4}, 0));
        line("int[], add short", ai, (v, p) -> v.getAndAdd(new int[] {4}, 0, (short) 3));
        line("int[], exactly", ai.withInvokeExactBehavior(), (v, p) -> v.get(new int[] {4}, 0));
        line("int[], exactly right", ai.withInvokeExactBehavior(), (v, p) -> (int) v.get(new int[] {4}, 0));
        line("back", ai.withInvokeExactBehavior().withInvokeBehavior(), (v, p) -> v.get(new int[] {4}, 0));
        line("same", ai, (v, p) -> v.withInvokeBehavior() == v);
        line("equals", ai, (v, p) -> v.equals(MethodHandles.arrayElementVarHandle(int[].class)) + " " + ai.equals(ai.withInvokeExactBehavior()));
        calls();
        return out.toString();
    }

    private interface M {
        Object run(MethodHandle h) throws Throwable;
    }

    private static void line(String n, MethodHandle h, M c) {
        String s;
        try {
            Object o = c.run(h);
            s = o == null ? "null" : o.getClass().getSimpleName() + " " + o;
        } catch (Throwable e) {
            s = e.getClass().getName() + ": " + e.getMessage();
        }
        out.append(n).append(" -> ").append(s).append('\n');
    }

    static String all(int i, String s, long j) {
        return i + s + j;
    }

    static Comparable<?> comparable(Comparable<?> c) {
        return c;
    }

    static void nothing() { }

    /** Calls of MethodHandles, by invoke, invokeExact and asType. */
    private static void calls() throws Throwable {
        var l = MethodHandles.lookup();
        Class<?>[] types = {int.class, long.class, double.class, float.class, byte.class, char.class, short.class, boolean.class, Object.class, Number.class, Comparable.class, String.class, Integer.class, Long.class, Character.class, Runnable.class, int[].class, Object[].class};
        Object[] values = {1, 2L, 3.0, 4f, (byte) 5, 'c', (short) 6, true, "s", new int[1], new String[1], null};
        for (Class<?> from : types) {
            for (Class<?> to : types) {
                String n = from.getSimpleName() + " as " + to.getSimpleName();
                MethodHandle same = MethodHandles.identity(from);
                line(n, same, h -> h.asType(MethodType.methodType(to, from)).type());
                line(n + " and back", same, h -> h.asType(MethodType.methodType(from, to)).type());
                for (Object v : values) {
                    line(n + ", " + (v == null ? "null" : v.getClass().getSimpleName()), same, h -> {
                        Object o = h.asType(MethodType.methodType(to, from)).invokeWithArguments(v);
                        return o == null || !o.getClass().isArray() ? o : "an array";
                    });
                }
            }
            line(from.getSimpleName() + " dropped", MethodHandles.identity(from), h -> h.asType(MethodType.methodType(void.class, from)).type());
            line("nothing as " + from.getSimpleName(), l.findStatic(Handles.class, "nothing", MethodType.methodType(void.class)), h -> h.asType(MethodType.methodType(from)).invokeWithArguments());
        }
        MethodHandle all = l.findStatic(Handles.class, "all", MethodType.methodType(String.class, int.class, String.class, long.class));
        line("exactly", all, h -> (String) h.invokeExact(1, "a", 2L));
        line("exactly, an Object for the result", all, h -> h.invokeExact(1, "a", 2L));
        line("exactly, an int for a long", all, h -> (String) h.invokeExact(1, "a", 2));
        line("exactly, too few", all, h -> (String) h.invokeExact(1, "a"));
        line("invoke", all, h -> h.invoke((byte) 1, (Object) "a", 'c'));
        line("invoke, boxes", all, h -> h.invoke((Object) (short) 1, "a", (Integer) 2));
        line("invoke, null for an int", all, h -> h.invoke((Integer) null, "a", 2));
        line("invoke, null for a String", all, h -> h.invoke(1, null, 2));
        line("invoke, too many", all, h -> h.invoke(1, "a", 2L, 3));
        line("invoke, a long for an int", all, h -> h.invoke(1L, "a", 2L));
        line("invoke, dropped", all, h -> {
            h.invoke(1, "a", 2L);
            return "dropped";
        });
        line("invokeWithArguments, too few", all, h -> h.invokeWithArguments(1, "a"));
        line("invokeWithArguments, a String for an int", all, h -> h.invokeWithArguments("b", "a", 1));
        MethodHandle c = l.findStatic(Handles.class, "comparable", MethodType.methodType(Comparable.class, Comparable.class));
        line("not comparable", c, h -> h.invoke((Object) Handles.class));
        line("comparable as Runnable", c, h -> (Runnable) h.invoke("s"));
    }
}
