package examples.memory;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.*;
/** {@link SharedNumber}, from the methods of interfaces, enums and records, from constructors and from odd control flow. */
public class SharedNumberElsewhere {
  static class Box { volatile int v; int x; long l; volatile Integer ref = 0; AtomicInteger a = new AtomicInteger(); int[] arr = new int[1]; }
  interface I {
    AtomicIntegerFieldUpdater<Box> U = AtomicIntegerFieldUpdater.newUpdater(Box.class, "v");
    default void updater(Box b) { U.set(b, U.get(b) + 1); }
    default void atomic(Box b) { b.a.set(b.a.get() + 1); }
    default void half(Box b) { int v; synchronized (b) { v = b.x; } synchronized (b) { b.x = v + 1; } }
    default void array(Box b) { b.arr[0]++; }
    default void lng(Box b) { b.l++; }
    sun.misc.Unsafe UNSAFE = un(); long OFF = off();
    static sun.misc.Unsafe un() { try { Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe"); f.setAccessible(true); return (sun.misc.Unsafe) f.get(null); } catch (Exception e) { throw new RuntimeException(e); } }
    static long off() { try { return UNSAFE.objectFieldOffset(Box.class.getDeclaredField("x")); } catch (Exception e) { throw new RuntimeException(e); } }
    default void unsafe(Box b) { UNSAFE.putInt(b, OFF, UNSAFE.getInt(b, OFF) + 1); }
    private int priv(Box b) { return b.x; }
    default void viaPrivate(Box b) { b.x = priv(b) + 1; }
    default void sleeps(Box b) throws InterruptedException { int v = b.x; Thread.sleep(1); b.x = v + 1; }
    static Runnable nested(Box b) { return () -> { Runnable r = () -> b.x++; r.run(); }; }
  }
  enum E implements I { ONE { @Override void go(Box b) { b.x++; } }; abstract void go(Box b); }
  record R(Box b) { R { b.x++; } int inc() { return b.x++; } }
  static class Sup { Sup(int i) {} }
  static class Ctor extends Sup { Ctor(Box b) { super(b.x++); } }
  static class CtorAtomic extends Sup { CtorAtomic(Box b) { super(set(b, b.a.get() + 1)); } static int set(Box b, int v) { b.a.set(v); return 0; } }
  static class CtorArr extends Sup { CtorArr(Box b) { super(b.arr[0]++); } }
  static class Init { final int k; Box b; { k = 1; } Init(Box b) { this.b = b; b.x += k; } }
  interface T { void run(Box b) throws Exception; }
  static Box two(T t) throws Exception { return two(t, t); }
  static Box two(T p, T q) throws Exception { Box b = new Box(); Thread s = th(p, b), u = th(q, b); s.start(); u.start(); s.join(); u.join(); return b; }
  static Thread th(T t, Box b) { return new Thread(() -> { try { t.run(b); } catch (Exception e) { throw new RuntimeException(e); } }); }
  static final I i = new I() {};
  public static String updater() throws Exception { return "" + two(i::updater).v; }
  public static String atomic() throws Exception { return "" + two(i::atomic).a.get(); }
  public static String half() throws Exception { return "" + two(i::half).x; }
  public static String array() throws Exception { return "" + two(i::array).arr[0]; }
  public static String lng() throws Exception { return "" + two(i::lng).l; }
  public static String unsafe() throws Exception { return "" + two(i::unsafe).x; }
  public static String viaPrivate() throws Exception { return "" + two(i::viaPrivate).x; }
  public static String sleeps() throws Exception { return "" + two(i::sleeps).x; }
  public static String nested() throws Exception { return "" + two(b -> I.nested(b).run()).x; }
  public static String enumBody() throws Exception { return "" + two(E.ONE::go).x; }
  public static String recordCtor() throws Exception { return "" + two(b -> new R(b)).x; }
  public static String recordMethod() throws Exception { Box b = new Box(); R r = new R(b); b.x = 0; Thread s = new Thread(r::inc), t = new Thread(r::inc); s.start(); t.start(); s.join(); t.join(); return "" + b.x; }
  public static String superArg() throws Exception { return "" + two(b -> new Ctor(b)).x; }
  public static String superArgAtomic() throws Exception { return "" + two(b -> new CtorAtomic(b)).a.get(); }
  public static String superArgArray() throws Exception { return "" + two(b -> new CtorArr(b)).arr[0]; }
  public static String initBlock() throws Exception { return "" + two(b -> new Init(b)).x; }
  public static String switchLoop() throws Exception { return "" + two(b -> { int k = 0; while (true) { switch (k++) { case 0: continue; case 1: b.x++; break; default: return; } } }).x; }
  public static String fin() throws Exception { return "" + two(b -> { int v = 0; try { v = b.x; if (v >= 0) throw new IllegalStateException(); } catch (IllegalStateException e) { v++; } finally { b.x = v; } }).x; }
  public static String compound() throws Exception { return "" + two(b -> { b.arr[b.x * 0] += 1; }).arr[0]; }
  public static String boxed() throws Exception { return "" + two(b -> b.ref++).ref; }
}
