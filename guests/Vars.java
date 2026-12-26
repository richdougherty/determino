import java.lang.invoke.*;
import java.nio.*;
/** VarHandles: every way of access, conversions, and the errors. */
public class Vars {
    int i = 1; volatile long l = 2; String s = "s"; byte b = 3; boolean z; double d = 1.5; final int f = 9; static int st = 4; static String ss = "x";
    public static void main(String[] a) throws Throwable {
        MethodHandles.Lookup L = MethodHandles.lookup();
        Vars v = new Vars();
        VarHandle I = L.findVarHandle(Vars.class, "i", int.class), J = L.findVarHandle(Vars.class, "l", long.class);
        VarHandle S = L.findVarHandle(Vars.class, "s", String.class), B = L.findVarHandle(Vars.class, "b", byte.class);
        VarHandle Z = L.findVarHandle(Vars.class, "z", boolean.class), D = L.findVarHandle(Vars.class, "d", double.class);
        VarHandle F = L.findVarHandle(Vars.class, "f", int.class);
        VarHandle T = L.findStaticVarHandle(Vars.class, "st", int.class), U = L.findStaticVarHandle(Vars.class, "ss", String.class);
        System.out.println((int) I.get(v) + " " + (int) I.getAndAdd(v, 5) + " " + (int) I.getVolatile(v) + " " + I.compareAndSet(v, 6, 7) + " " + (int) I.compareAndExchange(v, 7, 8) + " " + v.i);
        I.set(v, 10); I.setRelease(v, 11); I.setOpaque(v, 12); I.setVolatile(v, 13);
        System.out.println((int) I.getAcquire(v) + " " + (int) I.getOpaque(v) + " " + (int) I.getAndBitwiseOr(v, 2) + " " + (int) I.getAndBitwiseXor(v, 1) + " " + (int) I.getAndBitwiseAnd(v, 6) + " " + v.i);
        System.out.println((long) J.getAndAdd(v, 1L) + " " + (long) J.getAndSet(v, 9L) + " " + v.l);
        System.out.println((String) S.getAndSet(v, "t") + " " + S.compareAndSet(v, "t", "u") + " " + v.s);
        System.out.println((byte) B.getAndAdd(v, (byte) 127) + " " + v.b + " " + Z.compareAndSet(v, false, true) + " " + v.z);
        System.out.println((double) D.getAndAdd(v, 0.25) + " " + v.d + " " + (int) F.get(v));
        System.out.println((int) T.getAndAdd(1) + " " + st + " " + (String) U.getAndSet("y") + " " + ss);
        // Other types than its own: converted, as a method handle's.
        Object o = I.get(v); long wide = (long) (int) I.get(v); I.set(v, (short) 3);
        System.out.println(o + " " + wide + " " + v.i + " " + (Object) J.get(v));
        try { F.set(v, 1); } catch (UnsupportedOperationException e) { System.out.println("final"); }
        try { S.set(v, 5); } catch (WrongMethodTypeException e) { System.out.println(e.getMessage()); }
        try { I.withInvokeExactBehavior().set(v, (short) 1); } catch (WrongMethodTypeException e) { System.out.println(e.getMessage()); }
        try { int x = (int) I.get((Vars) null); } catch (NullPointerException e) { System.out.println("null"); }
        VarHandle E = MethodHandles.arrayElementVarHandle(int[].class), G = MethodHandles.arrayElementVarHandle(String[].class);
        int[] n = {1, 2, 3}; String[] t = {"a", "b"};
        E.setVolatile(n, 1, 20); G.set(t, 1, "c");
        System.out.println((int) E.getAndAdd(n, 1, 2) + " " + n[1] + " " + t[1] + " " + G.compareAndSet(t, 0, "a", "z") + " " + t[0]);
        try { E.get(n, 3); } catch (ArrayIndexOutOfBoundsException e) { System.out.println(e.getMessage()); }
        VarHandle view = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);
        byte[] bytes = new byte[8]; view.set(bytes, 0, 0x01020304); System.out.println(bytes[0] + " " + bytes[3] + " " + (int) view.get(bytes, 0));
        VarHandle buf = MethodHandles.byteBufferViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);
        ByteBuffer bb = ByteBuffer.allocate(16); buf.set(bb, 8, 5L); System.out.println(bb.get(8) + " " + (long) buf.get(bb, 8));
        MethodHandle get = I.toMethodHandle(VarHandle.AccessMode.GET_AND_ADD);
        System.out.println(get.type() + " " + (int) get.invokeExact(v, 1) + " " + v.i);
        System.out.println(I.varType() + " " + I.coordinateTypes() + " " + I.accessModeType(VarHandle.AccessMode.COMPARE_AND_SET) + " " + F.isAccessModeSupported(VarHandle.AccessMode.SET));
        System.out.println((int) L.unreflectVarHandle(Vars.class.getDeclaredField("i")).get(v));
        System.out.println(I);
    }
}
