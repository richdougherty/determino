package examples.arrays;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.agrona.UnsafeApi;

/**
 * One compare-and-set from 0 to 1 that the value allows, made by each kind of weak or strong CAS Java has. A weak
 * one may fail spuriously ({@code spuriousCasFailures}); a strong one never does. The kinds are
 * {@code ReleaseStoresTest}'s (this class can't be initialised outside the sandbox: Agrona's {@code UnsafeApi}).
 */
public class WeakCas {
    static final long X;
    static final long SX;
    static final Object STATICS;
    static final long INTS = UnsafeApi.arrayBaseOffset(int[].class);
    static final long BYTES = UnsafeApi.arrayBaseOffset(byte[].class);
    static final long A8 = BYTES + 8 + (8 - BYTES % 8) % 8;
    static final VarHandle CX;
    static final VarHandle INT_ELEMENT = MethodHandles.arrayElementVarHandle(int[].class);
    static final AtomicIntegerFieldUpdater<Cell> UX = AtomicIntegerFieldUpdater.newUpdater(Cell.class, "vx");

    static int sx;

    static final class Cell {
        int x;
        volatile int vx;
    }

    static {
        try {
            X = UnsafeApi.objectFieldOffset(Cell.class.getDeclaredField("x"));
            java.lang.reflect.Field f = WeakCas.class.getDeclaredField("sx");
            SX = UnsafeApi.staticFieldOffset(f);
            STATICS = UnsafeApi.staticFieldBase(f);
            CX = MethodHandles.lookup().findVarHandle(Cell.class, "x", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Prints "true 1" if the CAS succeeded, "false 0" if it failed, anything else if it did what a CAS can't. */
    public static String cas(String how) {
        String[] p = how.split(":");
        String kind = p[0];
        String op = p[1];
        Cell cell = new Cell();
        int[] ints = new int[2];
        byte[] bytes = new byte[32];
        AtomicInteger ai = new AtomicInteger();
        AtomicLong al = new AtomicLong();
        String zero = "0";
        AtomicReference<String> ar = new AtomicReference<>(zero);
        AtomicIntegerArray aa = new AtomicIntegerArray(2);
        sx = 0;
        boolean ok;
        long after;
        switch (kind) {
            case "vh" -> {
                ok = switch (op) {
                    case "weakCompareAndSet" -> CX.weakCompareAndSet(cell, 0, 1);
                    case "weakCompareAndSetPlain" -> CX.weakCompareAndSetPlain(cell, 0, 1);
                    case "weakCompareAndSetAcquire" -> CX.weakCompareAndSetAcquire(cell, 0, 1);
                    case "weakCompareAndSetRelease" -> CX.weakCompareAndSetRelease(cell, 0, 1);
                    case "compareAndSet" -> CX.compareAndSet(cell, 0, 1);
                    case "compareAndExchangeRelease" -> (int) CX.compareAndExchangeRelease(cell, 0, 1) == 0;
                    default -> throw new IllegalArgumentException(how);
                };
                after = cell.x;
            }
            case "vhArray" -> {
                ok = INT_ELEMENT.weakCompareAndSetPlain(ints, 1, 0, 1);
                after = ints[1];
            }
            case "internal" -> {
                ok = switch (op) {
                    case "weakCompareAndSetInt" -> UnsafeApi.weakCompareAndSetInt(cell, X, 0, 1);
                    case "weakCompareAndSetIntPlain" -> UnsafeApi.weakCompareAndSetIntPlain(cell, X, 0, 1);
                    case "weakCompareAndSetIntAcquire" -> UnsafeApi.weakCompareAndSetIntAcquire(cell, X, 0, 1);
                    case "weakCompareAndSetIntRelease" -> UnsafeApi.weakCompareAndSetIntRelease(cell, X, 0, 1);
                    case "compareAndSetInt" -> UnsafeApi.compareAndSetInt(cell, X, 0, 1);
                    case "compareAndExchangeIntAcquire" -> UnsafeApi.compareAndExchangeIntAcquire(cell, X, 0, 1) == 0;
                    default -> throw new IllegalArgumentException(how);
                };
                after = cell.x;
            }
            case "internalStatic" -> {
                ok = UnsafeApi.weakCompareAndSetInt(STATICS, SX, 0, 1);
                after = sx;
            }
            case "internalArray" -> {
                ok = switch (op) {
                    case "weakCompareAndSetInt" -> UnsafeApi.weakCompareAndSetInt(ints, INTS + 4, 0, 1);
                    case "weakCompareAndSetIntRelease" -> UnsafeApi.weakCompareAndSetIntRelease(ints, INTS + 4, 0, 1);
                    case "compareAndSetInt" -> UnsafeApi.compareAndSetInt(ints, INTS + 4, 0, 1);
                    default -> throw new IllegalArgumentException(how);
                };
                after = ints[1];
            }
            case "internalWide" -> {
                ok = UnsafeApi.weakCompareAndSetLong(bytes, A8, 0, 1);
                after = UnsafeApi.getLong(bytes, A8);
            }
            case "internalPart" -> {
                ok = op.startsWith("weak") ? UnsafeApi.weakCompareAndSetByte(ints, INTS + 5, (byte) 0, (byte) 1)
                        : UnsafeApi.compareAndSetByte(ints, INTS + 5, (byte) 0, (byte) 1);
                after = UnsafeApi.getByte(ints, INTS + 5);
            }
            case "atomic" -> {
                ok = switch (op) {
                    case "weakCompareAndSet" -> weak(ai);
                    case "weakCompareAndSetPlain" -> ai.weakCompareAndSetPlain(0, 1);
                    case "weakCompareAndSetVolatile" -> ai.weakCompareAndSetVolatile(0, 1);
                    case "weakCompareAndSetAcquire" -> ai.weakCompareAndSetAcquire(0, 1);
                    case "weakCompareAndSetRelease" -> ai.weakCompareAndSetRelease(0, 1);
                    case "compareAndSet" -> ai.compareAndSet(0, 1);
                    case "compareAndExchangeRelease" -> ai.compareAndExchangeRelease(0, 1) == 0;
                    default -> throw new IllegalArgumentException(how);
                };
                after = ai.get();
            }
            case "atomicLong" -> {
                ok = al.weakCompareAndSetVolatile(0, 1);
                after = al.get();
            }
            case "atomicRef" -> {
                ok = ar.weakCompareAndSetVolatile(zero, "1");
                after = Long.parseLong(ar.get());
            }
            case "atomicArray" -> {
                ok = switch (op) {
                    case "weakCompareAndSetVolatile" -> aa.weakCompareAndSetVolatile(1, 0, 1);
                    case "weakCompareAndSetPlain" -> aa.weakCompareAndSetPlain(1, 0, 1);
                    case "compareAndSet" -> aa.compareAndSet(1, 0, 1);
                    default -> throw new IllegalArgumentException(how);
                };
                after = aa.get(1);
            }
            case "updater" -> {
                ok = op.equals("compareAndSet") ? UX.compareAndSet(cell, 0, 1) : UX.weakCompareAndSet(cell, 0, 1);
                after = cell.vx;
            }
            default -> throw new IllegalArgumentException(how);
        }
        return ok + " " + after;
    }

    @SuppressWarnings("deprecation")
    private static boolean weak(AtomicInteger ai) {
        return ai.weakCompareAndSet(0, 1);
    }
}
