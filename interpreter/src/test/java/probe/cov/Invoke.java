package probe.cov;

import java.lang.invoke.*;

/** Method handles and VarHandles through Lookup. */
public class Invoke {
    int f = 5; static int sf = 6; volatile int v;
    int twice(int x) { return 2 * x + f; }
    static String cat(String a, int b) { return a + b; }
    Invoke() {}
    Invoke(int f) { this.f = f; }

    public static Object run() throws Throwable {
        StringBuilder b = new StringBuilder();
        MethodHandles.Lookup l = MethodHandles.lookup();
        MethodHandle cat = l.findStatic(Invoke.class, "cat", MethodType.methodType(String.class, String.class, int.class));
        b.append((String) cat.invokeExact("a", 1)).append(' ');
        MethodHandle twice = l.findVirtual(Invoke.class, "twice", MethodType.methodType(int.class, int.class));
        Invoke o = new Invoke();
        b.append((int) twice.invokeExact(o, 4)).append(' ').append((int) twice.bindTo(o).invokeExact(10)).append(' ');
        b.append(twice.invoke(o, (Integer) 3)).append(' ');
        MethodHandle ctor = l.findConstructor(Invoke.class, MethodType.methodType(void.class, int.class));
        b.append(((Invoke) ctor.invoke(9)).f).append(' ');
        MethodHandle g = l.findGetter(Invoke.class, "f", int.class), s = l.findSetter(Invoke.class, "f", int.class), sg = l.findStaticGetter(Invoke.class, "sf", int.class);
        s.invokeExact(o, 12); b.append((int) g.invokeExact(o)).append((int) sg.invokeExact()).append(' ');
        b.append((String) MethodHandles.insertArguments(cat, 1, 7).invokeExact("q")).append(' ');
        b.append((Object) cat.asType(MethodType.methodType(Object.class, Object.class, Object.class)).invoke("z", 2)).append(' ');
        b.append(cat.type()).append(twice.type().parameterCount()).append(' ');
        b.append(l.unreflect(Invoke.class.getDeclaredMethod("cat", String.class, int.class)).invoke("u", 3)).append(' ');
        b.append(cat.invokeWithArguments("w", 4)).append(' ');
        VarHandle vh = l.findVarHandle(Invoke.class, "v", int.class);
        vh.set(o, 3); b.append(vh.compareAndSet(o, 3, 4)).append((int) vh.getAndAdd(o, 10)).append((int) vh.getVolatile(o)).append(' ');
        VarHandle ah = MethodHandles.arrayElementVarHandle(int[].class); int[] a = new int[2]; ah.setRelease(a, 1, 8); b.append((int) ah.getAcquire(a, 1));
        MethodHandle id = MethodHandles.identity(String.class), c = MethodHandles.constant(int.class, 3);
        b.append(' ').append((String) id.invokeExact("i")).append((int) c.invokeExact());
        try { Object x = (Object) cat.invokeExact("a", 1); b.append("no-wmt"); } catch (WrongMethodTypeException e) { b.append(" WMT"); }
        return b.toString();
    }
}
