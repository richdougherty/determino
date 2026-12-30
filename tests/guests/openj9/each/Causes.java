import java.lang.invoke.*;
/** What was null, in the cases that `Nulls` hasn't: wide values, arrays with an index that was made, and handles. */
public class Causes {
    static int[] a, b; int at; long wide; static Causes none; double d; static int k; Causes next; static long l(){return 1;} static boolean f; static byte[] by;
    static class Own extends NullPointerException { }
    interface T { void go() throws Throwable; }
    static void t(String s, T t) { try { t.go(); System.out.println(s + ": nothing"); } catch (Throwable e) { System.out.println(s + ": " + e.getMessage()); } }
    static long arr(int[] x, long y, Causes z, Causes w) { return w.wide; }
    static long arr2(long y, int[] x, Causes z) { return z.wide; }
    public static void main(String[] s) throws Throwable {
        MethodHandle none = null;
        t("own", () -> { throw new Own(); });
        t("wide 1", () -> { Causes n = Causes.none; n.wide = 1; });
        t("wide l()", () -> { Causes n = Causes.none; n.wide = l(); });
        t("wide k", () -> { Causes n = Causes.none; n.wide = k; });
        t("wide 5000000000", () -> { Causes n = Causes.none; n.wide = 5000000000L; });
        t("wide sum", () -> { Causes n = Causes.none; n.wide = k + 5L; });
        t("index -1", () -> { Causes[][] x = {{null}}; int i = 0; x[0][i].next = null; });
        t("params", () -> arr(null, 1, null, null));
        t("params 2", () -> arr2(1, null, null));
        t("bytes", () -> { Causes.by[(k << 1) + 1]++; });
        t("shift", () -> { Causes[] x = new Causes[3]; int i = 1; x[i << 1].next = null; });
        t("bipush", () -> { Causes[] x = new Causes[333]; x[200].next = null; });
        t("sipush", () -> { Causes[] x = new Causes[40000]; x[30000].next = null; });
        t("ldc", () -> { Causes[] x = new Causes[40000]; x[39000].next = null; });
        t("bipush2", () -> { Causes[] x = new Causes[333]; x[77].next = null; });
        t("sync", () -> { synchronized (Causes.none) { } });
        t("throw", () -> { RuntimeException e = null; throw e; });
        t("iinc", () -> { Causes[] x = new Causes[3]; int i = 0; i++; x[i].next = null; });
        t("handle", () -> none.invoke());
        t("handle exact", () -> none.invokeExact());
        t("cond field", () -> { Causes x = null, y = null; (f ? x : y).next = null; });
        try { none.invokeExact(); } catch (Throwable e) { e.printStackTrace(System.out); }
        v();
    }
    static void v() throws Throwable { VarHandle v = null, w = MethodHandles.lookup().findVarHandle(Causes.class, "at", int.class);
        try { v.set(new Causes(), 1); } catch (Throwable t) { t.printStackTrace(System.out); }
        try { int i = (int) v.getAcquire(new Causes()); } catch (Throwable t) { t.printStackTrace(System.out); }
        try { v.compareAndSet(new Causes(), 1, 2); } catch (Throwable t) { t.printStackTrace(System.out); }
        try { w.set((Causes) null, 1); } catch (Throwable t) { t.printStackTrace(System.out); }
        try { w.compareAndSet((Causes) null, 1, 2); } catch (Throwable t) { t.printStackTrace(System.out); }
        try { w.set("no", 1); } catch (Throwable t) { t.printStackTrace(System.out); }
    }
}
