package examples.memory;

import java.lang.invoke.*;
import java.lang.reflect.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;

/** A shared number read, then written with one more, by two threads: one method for each way there is to read and write it. */
public class SharedNumber {
    public int x; static int sx; public volatile int vx; long lx;
    interface Thrower { void run() throws Throwable; }
    static void two(Thrower a) throws Exception {
        Runnable r = () -> { try { a.run(); } catch (Throwable t) { throw new RuntimeException(t); } };
        Thread s = new Thread(r), t = new Thread(r); s.start(); t.start(); s.join(); t.join();
    }
    static final VarHandle X; static final MethodHandle GET, SET; static final Field F; static final VarHandle EL = MethodHandles.arrayElementVarHandle(int[].class);
    static { try { X = MethodHandles.lookup().findVarHandle(SharedNumber.class, "x", int.class); GET = MethodHandles.lookup().findGetter(SharedNumber.class, "x", int.class); SET = MethodHandles.lookup().findSetter(SharedNumber.class, "x", int.class); F = SharedNumber.class.getField("x"); } catch (ReflectiveOperationException e) { throw new ExceptionInInitializerError(e); } }
    interface Counts {
        VarHandle H = handle();
        static VarHandle handle() { try { return MethodHandles.lookup().findVarHandle(SharedNumber.class, "x", int.class); } catch (ReflectiveOperationException e) { throw new RuntimeException(e); } }
        default void inc(SharedNumber r) { int v = (int) H.get(r); H.set(r, v + 1); }
        static void incStatic(SharedNumber r) { int v = (int) H.getVolatile(r); H.setVolatile(r, v + 1); }
        static Thrower lambda(SharedNumber r) { return () -> { int v = (int) H.getAcquire(r); H.setRelease(r, v + 1); }; }
        int[] ARR = new int[1];
        default void field(SharedNumber r) { r.x = r.x + 1; }
        default void array() { ARR[0]++; }
    }
    public static String field() throws Exception { SharedNumber r = new SharedNumber(); two(() -> r.x++); return "" + r.x; }
    public static String staticField() throws Exception { two(() -> sx++); return "" + sx; }
    public static String longField() throws Exception { SharedNumber r = new SharedNumber(); two(() -> r.lx++); return "" + r.lx; }
    public static String varHandle() throws Exception { SharedNumber r = new SharedNumber(); two(() -> { int v = (int) X.get(r); X.set(r, v + 1); }); return "" + r.x; }
    public static String varHandleInvokeExactMh() throws Exception { SharedNumber r = new SharedNumber(); MethodHandle g = X.toMethodHandle(VarHandle.AccessMode.GET_VOLATILE), s = X.toMethodHandle(VarHandle.AccessMode.SET_VOLATILE); two(() -> { int v = (int) g.invoke(r); s.invoke(r, v + 1); }); return "" + r.x; }
    public static String vhInDefault() throws Exception { SharedNumber r = new SharedNumber(); Counts c = new Counts() {}; two(() -> c.inc(r)); return "" + r.x; }
    public static String vhInInterfaceStatic() throws Exception { SharedNumber r = new SharedNumber(); two(() -> Counts.incStatic(r)); return "" + r.x; }
    public static String vhInInterfaceLambda() throws Exception { SharedNumber r = new SharedNumber(); Thrower t = Counts.lambda(r); two(t); return "" + r.x; }
    public static String fieldInDefault() throws Exception { SharedNumber r = new SharedNumber(); Counts c = new Counts() {}; two(() -> c.field(r)); return "" + r.x; }
    public static String arrayInDefault() throws Exception { Counts c = new Counts() {}; two(c::array); return "" + Counts.ARR[0]; }
    public static String methodHandle() throws Exception { SharedNumber r = new SharedNumber(); two(() -> { int v = (int) GET.invokeExact(r); SET.invokeExact(r, v + 1); }); return "" + r.x; }
    public static String methodHandleArgs() throws Exception { SharedNumber r = new SharedNumber(); two(() -> { int v = (int) GET.invokeWithArguments(r); SET.invokeWithArguments(r, v + 1); }); return "" + r.x; }
    public static String methodHandleBound() throws Exception { SharedNumber r = new SharedNumber(); MethodHandle g = GET.bindTo(r), s = SET.bindTo(r); two(() -> { int v = (int) g.invokeExact(); s.invokeExact(v + 1); }); return "" + r.x; }
    public static String reflectField() throws Exception { SharedNumber r = new SharedNumber(); two(() -> { int v = F.getInt(r); F.setInt(r, v + 1); }); return "" + r.x; }
    public static String reflectFieldObj() throws Exception { SharedNumber r = new SharedNumber(); two(() -> { Integer v = (Integer) F.get(r); F.set(r, v + 1); }); return "" + r.x; }
    public static String reflectArray() throws Exception { int[] a = new int[1]; two(() -> { int v = Array.getInt(a, 0); Array.setInt(a, 0, v + 1); }); return "" + a[0]; }
    public static String mhArray() throws Exception { int[] a = new int[1]; MethodHandle g = MethodHandles.arrayElementGetter(int[].class), s = MethodHandles.arrayElementSetter(int[].class); two(() -> { int v = (int) g.invokeExact(a, 0); s.invokeExact(a, 0, v + 1); }); return "" + a[0]; }
    public static String elementHandle() throws Exception { int[] a = new int[1]; two(() -> { int v = (int) EL.getAcquire(a, 0); EL.setRelease(a, 0, v + 1); }); return "" + a[0]; }
    public static String atomicGetSet() throws Exception { AtomicInteger a = new AtomicInteger(); two(() -> a.set(a.get() + 1)); return "" + a.get(); }
    public static String atomicRefs() throws Exception { AtomicInteger a = new AtomicInteger(); IntSupplier g = a::get; IntConsumer s = a::set; two(() -> s.accept(g.getAsInt() + 1)); return "" + a.get(); }
    public static String atomicViaNumber() throws Exception { AtomicInteger a = new AtomicInteger(); Number n = a; two(() -> a.set(n.intValue() + 1)); return "" + a.get(); }
    public static String atomicToString() throws Exception { AtomicInteger a = new AtomicInteger(); two(() -> a.set(Integer.parseInt(a.toString()) + 1)); return "" + a.get(); }
    public static String atomicConcat() throws Exception { AtomicInteger a = new AtomicInteger(); two(() -> a.set(Integer.parseInt("" + a) + 1)); return "" + a.get(); }
    public static String atomicReflect() throws Exception { AtomicInteger a = new AtomicInteger(); Method g = AtomicInteger.class.getMethod("get"), s = AtomicInteger.class.getMethod("set", int.class); two(() -> s.invoke(a, (Integer) g.invoke(a) + 1)); return "" + a.get(); }
    public static String atomicMh() throws Exception { AtomicInteger a = new AtomicInteger(); MethodHandle g = MethodHandles.lookup().findVirtual(AtomicInteger.class, "get", MethodType.methodType(int.class)); two(() -> a.set((int) g.invokeExact(a) + 1)); return "" + a.get(); }
    static class MyAtomic extends AtomicInteger { int read() { return get(); } void inc() { set(get() + 1); } }
    public static String atomicSubclass() throws Exception { MyAtomic a = new MyAtomic(); two(a::inc); return "" + a.read(); }
    public static String intBuffer() throws Exception { IntBuffer b = IntBuffer.allocate(1); two(() -> b.put(0, b.get(0) + 1)); return "" + b.get(0); }
    public static String wrapped() throws Exception { int[] a = new int[1]; IntBuffer b = IntBuffer.wrap(a); two(() -> b.put(0, a[0] + 1)); return "" + a[0]; }
    public static String direct() throws Exception { ByteBuffer b = ByteBuffer.allocateDirect(8); two(() -> b.putInt(0, b.getInt(0) + 1)); return "" + b.getInt(0); }
    public static String byteView() throws Exception { byte[] a = new byte[8]; VarHandle h = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN); two(() -> { int v = (int) h.get(a, 0); h.set(a, 0, v + 1); }); return "" + a[3]; }
    public static String syncMap() throws Exception { Map<String, Integer> m = Collections.synchronizedMap(new HashMap<>(Map.of("a", 0))); two(() -> m.put("a", m.get("a") + 1)); return "" + m.get("a"); }
    public static String concMap() throws Exception { Map<String, Integer> m = new java.util.concurrent.ConcurrentHashMap<>(Map.of("a", 0)); two(() -> m.put("a", m.get("a") + 1)); return "" + m.get("a"); }
    public static String buffer() throws Exception { StringBuffer b = new StringBuffer(); two(() -> { int n = b.length(); b.setLength(n + 1); }); return "" + b.length(); }
    public static String properties() throws Exception { System.setProperty("p", "0"); two(() -> System.setProperty("p", "" + (Integer.getInteger("p") + 1))); return System.getProperty("p"); }
    public static String threadName() throws Exception { Thread t = new Thread("0"); two(() -> t.setName("" + (Integer.parseInt(t.getName()) + 1))); return t.getName(); }
    public static String unsafe() throws Exception { Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe"); f.setAccessible(true); sun.misc.Unsafe u = (sun.misc.Unsafe) f.get(null); long o = u.objectFieldOffset(F); SharedNumber r = new SharedNumber(); two(() -> u.putInt(r, o, u.getInt(r, o) + 1)); return "" + r.x; }
    public static String functionOnElement() throws Exception { Object[] h = {0}; UnaryOperator<Object> f = v -> (Integer) v + 1; two(() -> h[0] = f.apply(h[0])); return "" + h[0]; }
    public static String multiArray() throws Exception { int[][] a = new int[1][1]; two(() -> a[0][0]++); return "" + a[0][0]; }
    record Rec(int[] a) {}
    public static String recordArr() throws Exception { Rec q = new Rec(new int[1]); two(() -> q.a()[0]++); return "" + q.a()[0]; }
    public static String byteField() throws Exception { byte[] a = new byte[1]; two(() -> a[0] += 1); return "" + a[0]; }
}
