import java.lang.invoke.*; import java.lang.reflect.*; import java.util.concurrent.atomic.*;
/** Which fields not even reflection changes, though they are made accessible. */
public class Unmodifiable {
    static final MethodHandle HANDLE = null; static final VarHandle VAR = null; static final Object OTHER = "other"; final MethodHandle own = null; static MethodHandle open;
    static final AtomicIntegerFieldUpdater<?> INTS = null; static final AtomicInteger ATOMIC = null; static final int NUMBER = "abc".length(); volatile int v; protected static final long LONG = NUMBER;
    static void sets(Class<?> c, String n, Object on, Object to) throws Throwable {
        Field f = c.getDeclaredField(n); String is = c.getSimpleName() + "." + n + ": ";
        try { f.setAccessible(true); } catch (Throwable t) { System.out.println(is + t); return; }
        try { Method m = Field.class.getDeclaredMethod("isUnmodifiable"); m.setAccessible(true); is += m.invoke(f) + " "; } catch (NoSuchMethodException e) { }
        try { f.set(on, to); is += "set to " + f.get(on); } catch (Throwable t) { is += t; }
        try { MethodHandles.lookup().unreflectSetter(f); is += ", has a setter"; } catch (Throwable t) { is += ", " + t; }
        System.out.println(is);
    }
    public static void main(String[] a) throws Throwable {
        Class<?> c = Unmodifiable.class; Object o = new Unmodifiable();
        for (String n : new String[] { "HANDLE", "VAR", "OTHER", "open", "INTS", "ATOMIC" }) sets(c, n, null, null);
        sets(c, "own", o, null); sets(c, "NUMBER", null, 7); sets(c, "LONG", null, 7); sets(c, "LONG", null, "x"); sets(c, "HANDLE", null, "x"); sets(c, "v", o, 3);
        sets(Integer.class, "value", 1234567, 1); sets(String.class, "hash", "x", 1); sets(AtomicInteger.class, "value", new AtomicInteger(), 1); sets(Integer.class, "value", null, 1); sets(Integer.class, "value", 1234567, "x");
        for (String n : new String[] { "in", "out", "err" }) sets(System.class, n, null, null);
        sets(MethodType.class, "rtype", MethodType.methodType(int.class), int.class); sets(Integer.class, "MAX_VALUE", null, 1); sets(java.util.ArrayList.class, "DEFAULT_CAPACITY", null, 11);
        try { Field f = c.getDeclaredField("LONG"); f.setAccessible(true); f.setLong(null, 9); System.out.println(f.getLong(null)); f = c.getDeclaredField("HANDLE"); f.setAccessible(true); f.setInt(null, 1); } catch (Throwable t) { System.out.println(t); }
    }
}
