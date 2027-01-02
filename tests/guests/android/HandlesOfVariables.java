import java.lang.invoke.*;
import java.nio.*;
import java.util.*;

public class HandlesOfVariables {
    boolean z; byte b = 5; char c = 'c'; short s = -7; int i = 40; long j = 1L << 40; float f = 1.5f; double d = 2.25; String t = "t"; Object o; final int fin = 9;
    static int si = 3; static long sj = 4; static String st = "st";

    static class Late { static int x; static { System.out.println("Late begins"); x = 77; } }

    interface Work { Object run() throws Throwable; }

    static void t(String name, Work w) {
        try { System.out.println(name + " = " + w.run()); }
        catch (Throwable e) { System.out.println(name + " ! " + e); }
    }

    public static void main(String[] args) throws Throwable {
        MethodHandles.Lookup l = MethodHandles.lookup();
        HandlesOfVariables v = new HandlesOfVariables();
        VarHandle z = l.findVarHandle(HandlesOfVariables.class, "z", boolean.class), b = l.findVarHandle(HandlesOfVariables.class, "b", byte.class);
        VarHandle c = l.findVarHandle(HandlesOfVariables.class, "c", char.class), s = l.findVarHandle(HandlesOfVariables.class, "s", short.class);
        VarHandle i = l.findVarHandle(HandlesOfVariables.class, "i", int.class), j = l.findVarHandle(HandlesOfVariables.class, "j", long.class);
        VarHandle f = l.findVarHandle(HandlesOfVariables.class, "f", float.class), d = l.findVarHandle(HandlesOfVariables.class, "d", double.class);
        VarHandle t = l.findVarHandle(HandlesOfVariables.class, "t", String.class), o = l.findVarHandle(HandlesOfVariables.class, "o", Object.class);
        VarHandle fin = l.findVarHandle(HandlesOfVariables.class, "fin", int.class);
        VarHandle si = l.findStaticVarHandle(HandlesOfVariables.class, "si", int.class), sj = l.findStaticVarHandle(HandlesOfVariables.class, "sj", long.class);
        VarHandle st = l.findStaticVarHandle(HandlesOfVariables.class, "st", String.class);
        System.out.println(i.varType() + " " + i.coordinateTypes() + " " + si.coordinateTypes());
        System.out.println(i.accessModeType(VarHandle.AccessMode.COMPARE_AND_SET) + " " + fin.isAccessModeSupported(VarHandle.AccessMode.SET));
        // Plain values of every type.
        System.out.println((boolean) z.get(v) + " " + (byte) b.get(v) + " " + (char) c.get(v) + " " + (short) s.get(v) + " " + (int) i.get(v));
        System.out.println((long) j.get(v) + " " + (float) f.get(v) + " " + (double) d.get(v) + " " + (String) t.get(v) + " " + (Object) o.get(v));
        z.set(v, true); b.setVolatile(v, (byte) -3); c.setRelease(v, 'x'); s.setOpaque(v, (short) 300); i.set(v, -1); j.setVolatile(v, -5L);
        f.set(v, 0.1f); d.setVolatile(v, 1e300); t.set(v, "u"); o.set(v, (Object) "any");
        System.out.println(v.z + " " + v.b + " " + v.c + " " + v.s + " " + v.i + " " + v.j + " " + v.f + " " + v.d + " " + v.t + " " + v.o);
        System.out.println((int) si.getVolatile() + " " + (long) sj.getAcquire() + " " + (String) st.getOpaque());
        si.set(8); sj.setVolatile(9L); st.setRelease("new"); System.out.println(si.get() + " " + sj.get() + " " + st.get());
        // Swaps.
        System.out.println(z.compareAndSet(v, true, false) + " " + b.compareAndSet(v, (byte) -3, (byte) 100) + " " + c.compareAndSet(v, 'y', 'z') + " " + s.weakCompareAndSetPlain(v, (short) 300, (short) -300));
        System.out.println(i.compareAndSet(v, -1, 10) + " " + j.compareAndSet(v, -5L, 50L) + " " + f.compareAndSet(v, 0.1f, 0.2f) + " " + d.compareAndSet(v, 1e300, 3.0) + " " + t.compareAndSet(v, "u", "w"));
        System.out.println((byte) b.compareAndExchange(v, (byte) 100, (byte) -100) + " " + (short) s.compareAndExchange(v, (short) 1, (short) 2) + " " + (int) i.compareAndExchangeAcquire(v, 10, 11)
            + " " + (long) j.compareAndExchangeRelease(v, 50L, -51L) + " " + (float) f.compareAndExchange(v, 0.2f, -0.3f) + " " + (double) d.compareAndExchange(v, 3.0, -3.5) + " " + (String) t.compareAndExchange(v, "w", "x"));
        System.out.println(v.z + " " + v.b + " " + v.c + " " + v.s + " " + v.i + " " + v.j + " " + v.f + " " + v.d + " " + v.t);
        // Updates, which wrap.
        System.out.println((byte) b.getAndAdd(v, (byte) -100) + " " + v.b + " " + (char) c.getAndAdd(v, (char) 1) + " " + v.c + " " + (short) s.getAndAdd(v, (short) 32767) + " " + v.s);
        System.out.println((int) i.getAndAdd(v, Integer.MAX_VALUE) + " " + v.i + " " + (long) j.getAndAddAcquire(v, 1L << 33) + " " + v.j + " " + (float) f.getAndAdd(v, 1f) + " " + v.f + " " + (double) d.getAndAddRelease(v, 1.0) + " " + v.d);
        System.out.println((int) i.getAndBitwiseOr(v, 0xff) + " " + v.i + " " + (long) j.getAndBitwiseAnd(v, 0xffffL) + " " + v.j + " " + (boolean) z.getAndBitwiseXor(v, true) + " " + v.z + " " + (byte) b.getAndBitwiseXorAcquire(v, (byte) -1) + " " + v.b);
        System.out.println((String) t.getAndSet(v, "last") + " " + v.t + " " + (boolean) z.getAndSet(v, false) + " " + v.z + " " + (double) d.getAndSetAcquire(v, 8.0) + " " + v.d);
        // Conversions.
        int wide = 5; short small = 6;
        long fromInt = (long) i.get(v); double more = (double) f.get(v); Object box = i.get(v); Integer own = (Integer) i.get(v); Number num = (Number) i.get(v);
        System.out.println(fromInt + " " + more + " " + box + " " + own + " " + num + " " + box.getClass());
        j.set(v, wide); d.set(v, small); System.out.println(v.j + " " + v.d); j.set(v, Integer.valueOf(12)); System.out.println(v.j);
        i.set(v, (Object) Short.valueOf((short) 13)); System.out.println(v.i); o.set(v, 14); System.out.println(v.o + " " + v.o.getClass());
        i.getAndAdd(v, 1); System.out.println(v.i); i.compareAndSet(v, 0, 1);
        Object asObject = v; System.out.println(i.get(asObject));
        // What doesn't fit.
        t("short of int", () -> (short) i.get(v)); t("long to int", () -> { i.set(v, 5L); return "set"; }); t("String to int", () -> { i.set(v, "x"); return 0; });
        t("too few", () -> i.get()); t("too many", () -> i.get(v, 1)); t("other class", () -> i.get("x")); t("other object", () -> i.get((Object) "x"));
        t("null object", () -> (int) i.get((HandlesOfVariables) null)); t("null handle", () -> (int) ((VarHandle) null).get(v)); t("null box", () -> { i.set(v, (Integer) null); return 0; });
        t("wrong box", () -> { i.set(v, (Object) 5L); return 0; }); t("String of Object", () -> { t.set(v, (Object) 5); return 0; }); t("final", () -> { fin.set(v, 5); return 0; }); t("final get", () -> (int) fin.get(v));
        t("add to String", () -> t.getAndAdd(v, "x")); t("or of float", () -> f.getAndBitwiseOr(v, 1f)); t("or of ref", () -> t.getAndBitwiseOr(v, "a")); t("add to boolean", () -> z.getAndAdd(v, true)); t("result of set", () -> (int) i.compareAndExchange(v, 15, 16));
        t("boolean to int", () -> (int) z.get(v)); t("null for a reference", () -> { t.set(v, null); return v.t; }); t("void of swap", () -> { i.compareAndSet(v, 1, 2); return 1; });
        VarHandle late = l.findStaticVarHandle(Late.class, "x", int.class); System.out.println("found"); System.out.println((int) late.get());
        // Arrays.
        VarHandle is = MethodHandles.arrayElementVarHandle(int[].class), bs = MethodHandles.arrayElementVarHandle(byte[].class), ls = MethodHandles.arrayElementVarHandle(long[].class), ss = MethodHandles.arrayElementVarHandle(String[].class);
        int[] ia = {1, 2, 3}; byte[] ba = new byte[40]; long[] la = {1, 2}; String[] sa = {"a", "b"};
        System.out.println(is.coordinateTypes()); is.set(ia, 1, 20); is.setVolatile(ia, 2, 30);
        System.out.println((int) is.getAndAdd(ia, 1, 5) + " " + is.compareAndSet(ia, 2, 30, 31) + " " + Arrays.toString(ia) + " " + (long) ls.getAndAdd(la, 1, 7L) + " " + Arrays.toString(la) + " " + (String) ss.getAndSet(sa, 0, "z") + Arrays.toString(sa));
        bs.set(ba, 3, (byte) 9); System.out.println((byte) bs.getAndAdd(ba, 3, (byte) 120) + " " + ba[3]);
        t("index 3", () -> (int) is.get(ia, 3)); t("index -1", () -> (int) is.get(ia, -1)); t("null array", () -> (int) is.get((int[]) null, 0)); t("other array", () -> (int) is.get(la, 0)); t("store", () -> { Object[] q = sa; MethodHandles.arrayElementVarHandle(Object[].class).set(q, 0, (Object) 5); return Arrays.toString(q); });
        t("of no array", () -> MethodHandles.arrayElementVarHandle(String.class));
        t("handle of other", () -> MethodHandles.arrayElementVarHandle(Object[].class).get((Object[]) sa, 1)); t("bounds string", () -> ss.get(sa, 7));
        // Views of bytes.
        for (ByteOrder order : new ByteOrder[] {ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN}) {
            Arrays.fill(ba, (byte) 0);
            VarHandle vi = MethodHandles.byteArrayViewVarHandle(int[].class, order), vl = MethodHandles.byteArrayViewVarHandle(long[].class, order), vs = MethodHandles.byteArrayViewVarHandle(short[].class, order), vc = MethodHandles.byteArrayViewVarHandle(char[].class, order), vf = MethodHandles.byteArrayViewVarHandle(float[].class, order), vd = MethodHandles.byteArrayViewVarHandle(double[].class, order);
            vi.set(ba, 1, 0x01020384); vl.set(ba, 5, 0x1122334455667788L); vs.set(ba, 13, (short) -2); vc.set(ba, 15, '\u1234'); vf.set(ba, 17, 1.5f); vd.set(ba, 21, -2.5);
            System.out.println(order + " " + Arrays.toString(ba));
            System.out.println((int) vi.get(ba, 1) + " " + (long) vl.get(ba, 5) + " " + (short) vs.get(ba, 13) + " " + (int) (char) vc.get(ba, 15) + " " + (float) vf.get(ba, 17) + " " + (double) vd.get(ba, 21));
            t("past", () -> (int) vi.get(ba, 37)); t("before", () -> (long) vl.get(ba, -1)); t("last", () -> (int) vi.get(ba, 36)); t("short array", () -> (long) vl.get(new byte[3], 0)); t("char add", () -> (char) vc.getAndAdd(ba, 0, 'a')); t("float or", () -> (float) vf.getAndBitwiseOr(ba, 0, 1f));
        }
        t("view of bytes", () -> MethodHandles.byteArrayViewVarHandle(byte[].class, ByteOrder.BIG_ENDIAN));
        VarHandle.fullFence(); VarHandle.acquireFence(); VarHandle.releaseFence(); VarHandle.loadLoadFence(); VarHandle.storeStoreFence();
        System.out.println("end");
    }
}
