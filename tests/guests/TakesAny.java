import java.lang.invoke.*;
/** Methods of handles that take whatever they are given: called by reflection, and as method references. */
public class TakesAny {
  interface R { Object r(); }  interface G { Object g(int[] a, int i); } interface X { int x(int y) throws Throwable; } interface V { void r(); }
  static void t(java.util.concurrent.Callable<?> c){ try { System.out.println(c.call()); } catch (java.lang.reflect.InvocationTargetException e) { System.out.println("ITE "+e.getCause()); } catch (Throwable e) { System.out.println(e); } }
  public static void main(String[] a) throws Throwable {
    MethodHandle h = MethodHandles.lookup().findStatic(Math.class,"abs",MethodType.methodType(int.class,int.class));
    VarHandle vh = MethodHandles.arrayElementVarHandle(int[].class);
    t(() -> MethodHandle.class.getMethod("invoke",Object[].class).invoke(h,(Object)new Object[]{-1}));
    t(() -> MethodHandle.class.getMethod("invokeExact",Object[].class).invoke(h,(Object)new Object[]{-1}));
    t(() -> VarHandle.class.getMethod("get",Object[].class).invoke(vh,(Object)new Object[]{new int[1],0}));
    t(() -> VarHandle.class.getMethod("compareAndSet",Object[].class).invoke(vh,(Object)new Object[]{new int[1],0,0,1}));
    t(() -> { MethodHandle u = MethodHandles.lookup().unreflect(MethodHandle.class.getMethod("invoke",Object[].class)); try { return u.invoke(h,new Object[]{-1}); } catch (Throwable e) { return e.toString(); } });
    t(() -> { V r = vh::get; return "made"; });
    t(() -> { V r = vh::get; r.r(); return "?"; });
    t(() -> { R r = vh::getVolatile; return r.r(); });
    t(() -> { G g = vh::get; return g.g(new int[]{5,6},1); });
    t(() -> { G g = vh::getAcquire; return g.g(new int[]{5,6},0); });
    t(() -> { X x = h::invoke; try { return x.x(-4); } catch (Throwable e) { return e.toString(); } });
    t(() -> { X x = h::invokeExact; try { return x.x(-5); } catch (Throwable e) { return e.toString(); } });
  }
}
