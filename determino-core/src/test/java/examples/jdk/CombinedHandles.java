package examples.jdk;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;

/** Method handles made of several: one part is a method of the program's that stores, and the next reads or writes there. */
public class CombinedHandles {
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

    private static int shared;

    private int n;
    private Object[] spill;

    private Object bump() {
        n = n + 1;
        return this;
    }

    private Object ensure() {
        if (spill == null) {
            spill = new Object[2];
        }
        return this;
    }

    private static int[] filled(int[] a) {
        a[0] = 8;
        return a;
    }

    private static int bumpShared(int by) {
        shared = shared + by;
        return by;
    }

    private static MethodHandle own(String name) throws ReflectiveOperationException {
        return LOOKUP.findVirtual(CombinedHandles.class, name, MethodType.methodType(Object.class));
    }

    /** {@code h}, its first argument passed through {@code first}. */
    private static MethodHandle after(MethodHandle first, MethodHandle h) {
        return MethodHandles.filterArguments(
                h.asType(h.type().changeParameterType(0, first.type().returnType())), 0, first);
    }

    public static String getter() throws Throwable {
        MethodHandle h = after(own("bump"), LOOKUP.findGetter(CombinedHandles.class, "n", int.class));
        return "" + (int) h.invokeExact(new CombinedHandles());
    }

    public static String unreflectedGetter() throws Throwable {
        MethodHandle h = after(own("bump"), LOOKUP.unreflectGetter(CombinedHandles.class.getDeclaredField("n")));
        return "" + (int) h.invokeExact(new CombinedHandles());
    }

    /** The setter's store is the later one: the method's may not land on top of it. */
    public static String setter() throws Throwable {
        MethodHandle h = after(own("bump"), LOOKUP.findSetter(CombinedHandles.class, "n", int.class));
        CombinedHandles o = new CombinedHandles();
        h.invokeExact(o, 7);
        Thread.sleep(1);
        return "" + o.n;
    }

    public static String unreflectedSetter() throws Throwable {
        MethodHandle h = after(own("bump"), LOOKUP.unreflectSetter(CombinedHandles.class.getDeclaredField("n")));
        CombinedHandles o = new CombinedHandles();
        h.invokeExact(o, 7);
        Thread.sleep(1);
        return "" + o.n;
    }

    public static String staticGetter() throws Throwable {
        MethodHandle get = LOOKUP.findStaticGetter(CombinedHandles.class, "shared", int.class);
        MethodHandle h = MethodHandles.foldArguments(
                MethodHandles.dropArguments(get, 0, int.class, int.class),
                LOOKUP.findStatic(
                        CombinedHandles.class, "bumpShared", MethodType.methodType(int.class, int.class)));
        shared = 1;
        return "" + (int) h.invokeExact(3);
    }

    public static String staticSetter() throws Throwable {
        MethodHandle set = LOOKUP.findStaticSetter(CombinedHandles.class, "shared", int.class);
        MethodHandle h = MethodHandles.filterArguments(
                set, 0, LOOKUP.findStatic(CombinedHandles.class, "bumpShared", MethodType.methodType(int.class, int.class)));
        shared = 5;
        h.invokeExact(3);
        Thread.sleep(1);
        return "" + shared;
    }

    public static String varHandle() throws Throwable {
        VarHandle v = LOOKUP.findVarHandle(CombinedHandles.class, "n", int.class);
        MethodHandle h = after(own("bump"), v.toMethodHandle(VarHandle.AccessMode.GET));
        return "" + (int) h.invokeExact(new CombinedHandles());
    }

    public static String varHandleInvoker() throws Throwable {
        VarHandle v = LOOKUP.findVarHandle(CombinedHandles.class, "n", int.class);
        MethodType type = MethodType.methodType(int.class, CombinedHandles.class);
        MethodHandle exact = MethodHandles.varHandleExactInvoker(VarHandle.AccessMode.GET, type).bindTo(v);
        MethodHandle any = MethodHandles.varHandleInvoker(VarHandle.AccessMode.GET, type).bindTo(v);
        return (int) after(own("bump"), exact).invokeExact(new CombinedHandles()) + " "
                + (int) after(own("bump"), any).invokeExact(new CombinedHandles());
    }

    public static String arrayElement() throws Throwable {
        MethodHandle first = LOOKUP.findStatic(
                CombinedHandles.class, "filled", MethodType.methodType(int[].class, int[].class));
        MethodHandle h = MethodHandles.filterArguments(MethodHandles.arrayElementGetter(int[].class), 0, first);
        return "" + (int) h.invokeExact(new int[2], 0);
    }

    /** Nashorn's setter of a property: make room for it, get the array, store there. */
    public static String madeRoomFor() throws Throwable {
        MethodHandle spill = LOOKUP.findGetter(CombinedHandles.class, "spill", Object[].class)
                .asType(MethodType.methodType(Object[].class, Object.class));
        MethodHandle set = MethodHandles.filterArguments(
                MethodHandles.arrayElementSetter(Object[].class), 0, MethodHandles.filterArguments(spill, 0, own("ensure")));
        CombinedHandles o = new CombinedHandles();
        set.invokeExact(o, 1, (Object) "x");
        return "" + o.spill[1];
    }

    /** A handle on a field still says which field it is of. */
    public static String revealed() throws Throwable {
        MethodHandle get = LOOKUP.findGetter(CombinedHandles.class, "n", int.class);
        MethodHandle set = LOOKUP.unreflectSetter(CombinedHandles.class.getDeclaredField("n"));
        return LOOKUP.revealDirect(get).getName() + " " + LOOKUP.revealDirect(set).getReferenceKind() + " "
                + MethodHandles.reflectAs(java.lang.reflect.Field.class, get).getName();
    }

    public static class Cell {
        public int n;

        public Object bump() {
            n = n + 1;
            return this;
        }
    }

    /** With a getter of {@link Cell#n} that is a constant of a class file, as compilers of other languages make them. */
    public static String withConstant(MethodHandle getter) throws Throwable {
        MethodHandle bump = LOOKUP.findVirtual(Cell.class, "bump", MethodType.methodType(Object.class));
        return "" + (int) after(bump, getter).invokeExact(new Cell());
    }

    /** The element setter's store is the later one: the method's may not land on top of it. */
    public static String arrayElementSet() throws Throwable {
        MethodHandle first = LOOKUP.findStatic(
                CombinedHandles.class, "filled", MethodType.methodType(int[].class, int[].class));
        MethodHandle h = MethodHandles.filterArguments(MethodHandles.arrayElementSetter(int[].class), 0, first);
        int[] a = new int[2];
        h.invokeExact(a, 0, 7);
        Thread.sleep(1);
        return "" + a[0];
    }

    /** The same with nothing combined: a plain store of the thread's own, then the setter. */
    public static String arrayElementSetAlone() throws Throwable {
        MethodHandle h = MethodHandles.arrayElementSetter(int[].class);
        int[] a = new int[2];
        a[0] = 8;
        h.invokeExact(a, 0, 7);
        Thread.sleep(1);
        return "" + a[0];
    }
}
