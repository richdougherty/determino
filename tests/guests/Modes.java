import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** What each access mode of a VarHandle gives, for each kind of variable: three rounds of the same methods, the last with
 * what throws. The first is the interpreter's, so that all names are found. */
public class Modes {
    int i = 3;
    long l = 1L << 40;
    boolean z;
    byte b = -3;
    short s = -300;
    char c = 'x';
    float f = 1.5f;
    double d = 2.5;
    String text = "one";
    Object any = "any";
    final int fixed = 7;
    static int number = 11;
    static String name = "static";

    static final VarHandle I, L, Z, B, S, C, F, D, TEXT, ANY, FIXED, NUMBER, NAME;
    static final VarHandle INTS = MethodHandles.arrayElementVarHandle(int[].class);
    static final VarHandle LONGS = MethodHandles.arrayElementVarHandle(long[].class);
    static final VarHandle BYTES = MethodHandles.arrayElementVarHandle(byte[].class);
    static final VarHandle FLAGS = MethodHandles.arrayElementVarHandle(boolean[].class);
    static final VarHandle TEXTS = MethodHandles.arrayElementVarHandle(String[].class);
    static final VarHandle EXACT;

    static {
        try {
            MethodHandles.Lookup look = MethodHandles.lookup();
            I = look.findVarHandle(Modes.class, "i", int.class);
            L = look.findVarHandle(Modes.class, "l", long.class);
            Z = look.findVarHandle(Modes.class, "z", boolean.class);
            B = look.findVarHandle(Modes.class, "b", byte.class);
            S = look.findVarHandle(Modes.class, "s", short.class);
            C = look.findVarHandle(Modes.class, "c", char.class);
            F = look.findVarHandle(Modes.class, "f", float.class);
            D = look.findVarHandle(Modes.class, "d", double.class);
            TEXT = look.findVarHandle(Modes.class, "text", String.class);
            ANY = look.findVarHandle(Modes.class, "any", Object.class);
            FIXED = look.findVarHandle(Modes.class, "fixed", int.class);
            NUMBER = look.findStaticVarHandle(Modes.class, "number", int.class);
            NAME = look.findStaticVarHandle(Modes.class, "name", String.class);
            EXACT = I.withInvokeExactBehavior();
        } catch (ReflectiveOperationException e) {
            throw new Error(e);
        }
    }

    static long ints(Modes o, int x) {
        long r = (int) I.get(o);
        I.set(o, x);
        r = r * 31 + (int) I.getVolatile(o);
        I.setVolatile(o, x + 1);
        r = r * 31 + (int) I.getAcquire(o);
        I.setRelease(o, x + 2);
        r = r * 31 + (int) I.getOpaque(o);
        I.setOpaque(o, x + 3);
        r = r * 31 + (I.compareAndSet(o, x, 1) ? 1 : 2);
        r = r * 31 + (I.compareAndSet(o, x + 3, x) ? 1 : 2);
        r = r * 31 + (int) I.compareAndExchange(o, x, x + 4);
        r = r * 31 + (int) I.compareAndExchangeAcquire(o, x, 0);
        r = r * 31 + (int) I.compareAndExchangeRelease(o, x + 4, x + 5);
        r = r * 31 + (I.weakCompareAndSet(o, 0, 1) ? 1 : 2);
        r = r * 31 + (I.weakCompareAndSetPlain(o, 0, 1) ? 1 : 2);
        r = r * 31 + (int) I.getAndSet(o, x + 6);
        r = r * 31 + (int) I.getAndAdd(o, 5);
        I.getAndAdd(o, 7);
        I.getAndSet(o, 1 + (int) I.get(o));
        return r * 31 + o.i;
    }

    static long rarer(Modes o, int x) {
        long r = (int) I.getAndAddAcquire(o, x);
        r = r * 31 + (int) I.getAndSetRelease(o, x);
        r = r * 31 + (int) I.getAndBitwiseOr(o, 12);
        r = r * 31 + (int) I.getAndBitwiseXorAcquire(o, 5);
        return r * 31 + o.i;
    }

    static long longs(Modes o, int x) {
        long r = (long) L.get(o);
        L.set(o, r + x);
        r = r * 31 + (long) L.getVolatile(o);
        L.setVolatile(o, r);
        r = r * 31 + (long) L.getOpaque(o);
        L.setRelease(o, 5L);
        r = r * 31 + (L.compareAndSet(o, 5L, 1L << 50) ? 1 : 2);
        r = r * 31 + (long) L.compareAndExchange(o, 1L << 50, 9L);
        r = r * 31 + (long) L.getAndSet(o, 1L << 33);
        r = r * 31 + (long) L.getAndAdd(o, 1L << 34);
        L.getAndAdd(o, 3L);
        return r * 31 + o.l;
    }

    static long small(Modes o, int x) {
        long r = (byte) B.get(o) + (short) S.get(o) + (char) C.get(o) + ((boolean) Z.get(o) ? 1 : 0);
        B.set(o, (byte) (x + 200));
        S.setVolatile(o, (short) (x + 70000));
        C.setRelease(o, (char) (x - 1));
        Z.setOpaque(o, x % 2 == 0);
        r = r * 31 + (byte) B.getVolatile(o) + (short) S.getAcquire(o) + (char) C.getOpaque(o);
        r = r * 31 + (B.compareAndSet(o, (byte) (x + 200), (byte) 130) ? 1 : 2);
        r = r * 31 + (S.compareAndSet(o, (short) 1, (short) 2) ? 1 : 2);
        r = r * 31 + (Z.compareAndSet(o, true, false) ? 1 : 2);
        return r * 31 + o.b + o.s + o.c + (o.z ? 1 : 0);
    }

    static long floats(Modes o, int x) {
        double r = (float) F.get(o) + (double) D.getVolatile(o);
        F.setVolatile(o, x + 0.5f);
        D.set(o, x + 0.25);
        r = r * 31 + (F.compareAndSet(o, x + 0.5f, 1f) ? 1 : 2) + (D.compareAndSet(o, 1.0, 2.0) ? 1 : 2);
        return Double.doubleToLongBits(r + o.f + o.d);
    }

    static String texts(Modes o, int x) {
        String r = (String) TEXT.get(o);
        TEXT.set(o, "two");
        r += (String) TEXT.getVolatile(o);
        r += TEXT.compareAndSet(o, "two", "three");
        r += (String) TEXT.compareAndExchange(o, "three", null);
        r += (String) TEXT.getAndSet(o, "four");
        ANY.setRelease(o, "other" + x);
        r += (Object) ANY.getAcquire(o);
        return r + (int) FIXED.get(o) + o.text;
    }

    static String statics(Modes o, int x) {
        String r = (String) NAME.getAcquire() + (int) NUMBER.get();
        NAME.setVolatile("name" + x);
        NUMBER.set(x);
        r += (int) NUMBER.getAndAdd(3);
        r += NUMBER.compareAndSet(x + 3, x + 5);
        return r + (String) NAME.get() + number;
    }

    static long arrays(Modes o, int x) {
        int[] a = o.numbers;
        long[] b = o.wide;
        long r = (int) INTS.get(a, x % 3);
        INTS.set(a, 1, x);
        r = r * 31 + (int) INTS.getVolatile(a, 1);
        INTS.setRelease(a, 2, x + 1);
        r = r * 31 + (INTS.compareAndSet(a, 2, x + 1, x + 2) ? 1 : 2);
        r = r * 31 + (int) INTS.getAndAdd(a, 0, 4);
        LONGS.setVolatile(b, x % 2, 1L << 45);
        r = r * 31 + (long) LONGS.get(b, x % 2);
        BYTES.set(o.bytes, 1, (byte) 200);
        FLAGS.set(o.flags, 0, true);
        r = r * 31 + (byte) BYTES.get(o.bytes, 1) + ((boolean) FLAGS.getVolatile(o.flags, 0) ? 1 : 0);
        TEXTS.setVolatile(o.names, 1, "x" + x);
        r = r * 31 + ((String) TEXTS.get(o.names, 1)).length();
        return r * 31 + a[0] + a[1] + a[2] + b[0] + b[1];
    }

    int[] numbers = {1, 2, 3};
    long[] wide = {4, 5};
    byte[] bytes = new byte[2];
    boolean[] flags = new boolean[1];
    String[] names = new String[2];
    final AtomicInteger atomic = new AtomicInteger();
    final AtomicLong atomicLong = new AtomicLong();
    final AtomicReference<String> reference = new AtomicReference<>("r");
    final AtomicBoolean flag = new AtomicBoolean();

    static long atomics(Modes o, int x) {
        AtomicInteger a = o.atomic;
        long r = a.compareAndSet(a.get(), x) ? 1 : 2;
        r = r * 31 + a.incrementAndGet();
        a.lazySet(9);
        r = r * 31 + a.getAndSet(5) + a.getPlain() + a.getOpaque();
        r = r * 31 + a.updateAndGet(v -> v + 2);
        r = r * 31 + (o.atomicLong.compareAndSet(0, 1L << 40) ? 1 : 2) + o.atomicLong.getAndAdd(2);
        r = r * 31 + (o.reference.compareAndSet("r", "s") ? 1 : 2) + o.reference.getAndSet("t").length();
        return r * 31 + (o.flag.compareAndSet(false, true) ? 1 : 2);
    }

    static int exact(Modes o, int x) {
        EXACT.setVolatile(o, x);
        return (int) EXACT.get(o);
    }

    static String nothing(Modes o, int x) {
        try {
            return "" + (int) I.getVolatile(o);
        } catch (NullPointerException e) {
            return "null";
        }
    }

    static String outside(Modes o, int x) {
        try {
            return "" + (int) INTS.getAcquire(o.numbers, x);
        } catch (IndexOutOfBoundsException e) {
            return e.getMessage();
        }
    }

    static String wrong(Modes o, int x) {
        Object of = x == 9 ? "a text" : o;
        try {
            return "" + (int) I.get((Modes) null == o ? of : o) + (Object) TEXTS.get(o == null ? new Integer[1] : o.names, 0);
        } catch (RuntimeException e) {
            return e.getClass().getName();
        }
    }

    static void round(Modes o, int x) {
        System.out.println(ints(o, x));
        System.out.println(rarer(o, x));
        System.out.println(longs(o, x));
        System.out.println(small(o, x));
        System.out.println(floats(o, x));
        System.out.println(texts(o, x));
        System.out.println(statics(o, x));
        System.out.println(arrays(o, x));
        System.out.println(atomics(o, x));
        System.out.println(exact(o, x));
        System.out.println(nothing(x == 9 ? null : o, x));
        System.out.println(outside(o, x == 9 ? 9 : 1));
        System.out.println(wrong(x == 9 ? null : o, x));
    }

    public static void main(String[] args) {
        Modes o = new Modes();
        round(o, 4);
        round(o, 5);
        round(new Modes(), 9);
    }
}
