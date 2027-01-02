import java.lang.invoke.*;
import java.util.*;

public class HandlesOfMethods {
    int i = 4; long j = 5; String s = "s"; static double sd = 1.5; static String ss = "ss"; volatile int vi = 6;
    HandlesOfMethods() {} HandlesOfMethods(int i, String s) { this.i = i; this.s = s; }
    public String toString() { return "HandlesOfMethods(" + i + ", " + s + ")"; }
    int add(int a) { return i + a; }
    long wide(long a, double b, int c) { return a + (long) b + c + j; }
    private String hidden(String t) { return t + "!"; }
    static int plus(int a, int b) { return a + b; }
    static double mixed(byte a, char b, float c, double d, long e, Object f, boolean g) { return a + b + c + d + e + (f == null ? 0 : f.hashCode()) + (g ? 1 : 0); }
    static void nothing() { System.out.println("nothing"); }
    static void prints(Object o) { System.out.println("prints " + o); }
    static String joined(Object... all) { return Arrays.toString(all); }
    static int fails(int a) { throw new IllegalStateException("fails " + a); }
    static boolean big(int a) { return a > 10; }
    static String caught(IllegalStateException e, int a) { return "caught " + e.getMessage() + " " + a; }
    static String str(int a) { return "str" + a; }
    static int len(String s) { return s.length(); }
    static class Below extends HandlesOfMethods { String who() { return "below"; } int add(int a) { return -1; } static MethodHandles.Lookup l() { return MethodHandles.lookup(); } }
    interface Shape { int sides(); default String told() { return "sides " + sides(); } }
    interface Work { Object run() throws Throwable; }
    static class Late { static int x = 3; static { System.out.println("Late begins"); } static int get() { return 9; } }
    static void t(String name, Work w) {
        try { System.out.println(name + " = " + w.run()); }
        catch (Throwable e) { System.out.println(name + " ! " + e); }
    }
    static MethodType mt(Class<?> r, Class<?>... p) { return MethodType.methodType(r, p); }

    public static void main(String[] args) throws Throwable {
        MethodHandles.Lookup l = MethodHandles.lookup();
        HandlesOfMethods m = new HandlesOfMethods(); Below below = new Below();
        MethodHandle add = l.findVirtual(HandlesOfMethods.class, "add", mt(int.class, int.class)), wide = l.findVirtual(HandlesOfMethods.class, "wide", mt(long.class, long.class, double.class, int.class));
        MethodHandle plus = l.findStatic(HandlesOfMethods.class, "plus", mt(int.class, int.class, int.class)), mixed = l.findStatic(HandlesOfMethods.class, "mixed", mt(double.class, byte.class, char.class, float.class, double.class, long.class, Object.class, boolean.class));
        MethodHandle nothing = l.findStatic(HandlesOfMethods.class, "nothing", mt(void.class)), prints = l.findStatic(HandlesOfMethods.class, "prints", mt(void.class, Object.class));
        System.out.println(add + " " + plus.type() + " " + plus);
        System.out.println((int) add.invokeExact(m, 3) + " " + (long) wide.invokeExact(m, 1L << 40, 2.5, 7) + " " + (int) plus.invokeExact(1, 2));
        System.out.println((double) mixed.invokeExact((byte) -1, 'a', 0.5f, 2.25, 1L << 33, (Object) "x", true)); nothing.invokeExact(); prints.invokeExact((Object) "it");
        System.out.println((int) add.invoke(below, 3) + " " + (long) add.invoke(m, (short) 3) + " " + add.invoke(m, Integer.valueOf(4)) + " " + (Object) plus.invoke((Object) 1, (byte) 2));
        prints.invoke(5); prints.invoke(2.5f); Object none = prints.invoke("result"); System.out.println(none + " " + (int) prints.invoke(1)); plus.invoke(1, 2);
        t("exact", () -> (long) plus.invokeExact(1, 2)); t("exact object", () -> plus.invokeExact(1, 2)); t("few", () -> (int) plus.invoke(1)); t("long for int", () -> (int) plus.invoke(1L, 2)); t("String for int", () -> (int) plus.invoke("a", 2));
        t("Object for int", () -> (int) plus.invoke((Object) "a", 2)); t("Object Long for int", () -> (int) plus.invoke((Object) 5L, 2)); t("null for int", () -> (int) plus.invoke((Integer) null, 2)); t("null receiver", () -> (int) add.invoke((HandlesOfMethods) null, 2)); t("null handle", () -> ((MethodHandle) null).invoke());
        t("wrong receiver", () -> (int) add.invoke((Object) "q", 2)); t("result", () -> (String) plus.invoke(1, 2)); t("throws", () -> (int) l.findStatic(HandlesOfMethods.class, "fails", mt(int.class, int.class)).invoke(1));
        // Constructors, strings, private methods, above, interfaces.
        MethodHandle make = l.findConstructor(HandlesOfMethods.class, mt(void.class, int.class, String.class)); System.out.println((HandlesOfMethods) make.invokeExact(8, "made") + " " + make.invoke(9, "too") + " " + make.type());
        t("String", () -> (String) l.findConstructor(String.class, mt(void.class, char[].class)).invoke(new char[] {'h', 'i'}));
        System.out.println((String) l.findVirtual(HandlesOfMethods.class, "hidden", mt(String.class, String.class)).invoke(m, "h") + " " + (int) l.findVirtual(String.class, "length", mt(int.class)).invokeExact("four") + " " + (String) l.findVirtual(Object.class, "toString", mt(String.class)).invoke(m));
        t("special", () -> (int) Below.l().findSpecial(HandlesOfMethods.class, "add", mt(int.class, int.class), Below.class).invoke(below, 3));
        Shape square = () -> 4; System.out.println((int) l.findVirtual(Shape.class, "sides", mt(int.class)).invoke(square) + " " + (String) l.findVirtual(Shape.class, "told", mt(String.class)).invoke(square) + " " + (int) l.findVirtual(List.class, "size", mt(int.class)).invoke((List) new ArrayList()));
        // Fields.
        MethodHandle gi = l.findGetter(HandlesOfMethods.class, "i", int.class), pj = l.findSetter(HandlesOfMethods.class, "j", long.class), ps = l.findSetter(HandlesOfMethods.class, "s", String.class), gd = l.findStaticGetter(HandlesOfMethods.class, "sd", double.class), pd = l.findStaticSetter(HandlesOfMethods.class, "sd", double.class), pss = l.findStaticSetter(HandlesOfMethods.class, "ss", String.class);
        System.out.println((int) gi.invokeExact(m) + " " + gi.invoke(m) + " " + (double) gd.invokeExact() + " " + gi.type() + " " + pj.type()); pj.invokeExact(m, 50L); pj.invoke(m, 51); ps.invoke(m, "set"); pd.invoke(2); pss.invokeExact("static"); System.out.println(m.j + " " + m.s + " " + sd + " " + ss);
        t("wrong value", () -> { ps.invoke(m, (Object) 5); return m.s; });
        System.out.println((int) l.findStaticGetter(Late.class, "x", int.class).invoke() + " " + (int) l.findGetter(HandlesOfMethods.class, "vi", int.class).invoke(m)); 
        // Those that change a call.
        MethodHandle bound = add.bindTo(m); System.out.println((int) bound.invokeExact(6) + " " + bound.type() + " " + bound.invokeWithArguments(7) + " " + plus.invokeWithArguments(1, 5) + " " + mixed.invokeWithArguments((byte) 1, 'b', 1f, 1d, 1L, null, false));
        MethodHandle asLong = plus.asType(mt(long.class, int.class, Integer.class)); System.out.println((long) asLong.invokeExact(4, (Integer) 5) + " " + asLong.type()); t("as type", () -> (int) asLong.invokeExact(1, 2)); t("as type not", () -> plus.asType(mt(String.class, int.class, int.class)));
        System.out.println((int) MethodHandles.dropArguments(plus, 1, String.class, long.class).invoke(1, "x", 5L, 2) + " " + (int) MethodHandles.insertArguments(plus, 1, 30).invokeExact(1));
        MethodHandle big = l.findStatic(HandlesOfMethods.class, "big", mt(boolean.class, int.class)), str = l.findStatic(HandlesOfMethods.class, "str", mt(String.class, int.class)), len = l.findStatic(HandlesOfMethods.class, "len", mt(int.class, String.class));
        MethodHandle guard = MethodHandles.guardWithTest(big, str, MethodHandles.dropArguments(MethodHandles.constant(String.class, "small"), 0, int.class)); System.out.println((String) guard.invokeExact(11) + " " + (String) guard.invokeExact(3));
        MethodHandle fails = l.findStatic(HandlesOfMethods.class, "fails", mt(int.class, int.class)).asType(mt(Object.class, int.class)), caught = l.findStatic(HandlesOfMethods.class, "caught", mt(String.class, IllegalStateException.class, int.class)).asType(mt(Object.class, IllegalStateException.class, int.class));
        t("catches", () -> MethodHandles.catchException(fails, IllegalStateException.class, caught).invoke(3));
        System.out.println((int) MethodHandles.filterReturnValue(str, len).invokeExact(1000) + " " + (int) MethodHandles.filterArguments(plus, 0, len).invokeExact("seven77", 1) + " " + (int) MethodHandles.permuteArguments(plus, mt(int.class, int.class, String.class), 0, 0).invoke(21, "z") + " " + (int) MethodHandles.foldArguments(MethodHandles.dropArguments(plus, 2, int.class), plus).type().parameterCount());
        System.out.println((int) MethodHandles.foldArguments(l.findStatic(HandlesOfMethods.class, "plus", mt(int.class, int.class, int.class)), MethodHandles.identity(int.class)).invoke(5) + " " + (int) MethodHandles.collectArguments(plus, 1, plus).invoke(1, 2, 3) + " " + (long) MethodHandles.identity(long.class).invokeExact(1L << 50) + " " + (double) MethodHandles.identity(double.class).invokeExact(0.1));
        MethodHandle joined = l.findStatic(HandlesOfMethods.class, "joined", mt(String.class, Object[].class)); System.out.println(joined.isVarargsCollector() + " " + (String) joined.invoke(1, 2L, "x") + " " + (String) joined.invoke() + " " + (String) joined.invokeExact(new Object[] {"e"})); t("many to one", () -> joined.invokeWithArguments(1, 2, 3));
        System.out.println((int) plus.asSpreader(Object[].class, 2).invoke(new Object[] {3, 4}) + " " + (int) plus.asSpreader(int[].class, 2).invoke(new int[] {3, 5}) + " " + (String) joined.asCollector(Object[].class, 2).invoke("a", "b")); t("spread too few", () -> (int) plus.asSpreader(Object[].class, 2).invoke(new Object[] {3}));
        t("explicit", () -> (byte) MethodHandles.explicitCastArguments(plus, mt(byte.class, long.class, double.class)).invokeExact(300L, 2.9)); t("array get", () -> (int) MethodHandles.arrayElementGetter(int[].class).invokeExact(new int[] {1, 2}, 1)); t("array set", () -> { long[] a = new long[2]; MethodHandles.arrayElementSetter(long[].class).invokeExact(a, 1, 9L); return Arrays.toString(a); }); t("array of objects", () -> (String) MethodHandles.arrayElementGetter(String[].class).invoke(new String[] {"o"}, 0));
        t("throw", () -> (int) MethodHandles.throwException(int.class, Exception.class).invoke(new Exception("thrown"))); 
        t("static getter through another", () -> (double) MethodHandles.filterReturnValue(gd, MethodHandles.identity(double.class)).invoke());
        t("invoker", () -> (int) MethodHandles.invoker(plus.type()).invoke(plus, 1, 2)); t("exact invoker", () -> (int) MethodHandles.exactInvoker(plus.type()).invoke(plus, 1, 2)); t("spread invoker", () -> MethodHandles.spreadInvoker(plus.type(), 0).invoke(plus, new Object[] {3, 9}));
        // VarHandles by handles, and what a handle stands for.
        VarHandle vh = l.findVarHandle(HandlesOfMethods.class, "i", int.class); MethodHandle cas = MethodHandles.varHandleExactInvoker(VarHandle.AccessMode.COMPARE_AND_SET, vh.accessModeType(VarHandle.AccessMode.COMPARE_AND_SET)), get = MethodHandles.varHandleInvoker(VarHandle.AccessMode.GET, mt(long.class, HandlesOfMethods.class));
        t("by a VarHandle", () -> (boolean) cas.invoke(vh, m, 4, 44) + " " + m.i + " " + (long) get.invoke(vh, m)); t("to handle", () -> (int) vh.toMethodHandle(VarHandle.AccessMode.GET_AND_ADD).invoke(m, 1) + " " + m.i);
        for (MethodHandle h : new MethodHandle[] {add, plus, gi, gd, make, pj}) { MethodHandleInfo info = l.revealDirect(h); System.out.println(info.getReferenceKind() + " " + info.reflectAs(java.lang.reflect.Member.class, l)); }
        t("unreflect", () -> (int) l.unreflect(HandlesOfMethods.class.getDeclaredMethod("add", int.class)).invoke(m, 1)); t("no method", () -> l.findStatic(HandlesOfMethods.class, "nope", mt(void.class))); t("no access", () -> MethodHandles.publicLookup().findVirtual(HandlesOfMethods.class, "hidden", mt(String.class, String.class)));
        CallSite site = new MutableCallSite(plus); System.out.println((int) site.dynamicInvoker().invoke(2, 2)); site.setTarget(MethodHandles.insertArguments(MethodHandles.dropArguments(plus, 0, int.class), 0, 9)); System.out.println((int) site.dynamicInvoker().invoke(3, 3));
        System.out.println("end");
    }
}
