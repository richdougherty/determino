package examples.memory;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** A field read twice while another thread writes it, the first time through a handle or by reflection. */
public class ReadsByTheJvm {
    int x;
    static int s;

    private static final VarHandle VAR;
    private static final MethodHandle GETTER, UNREFLECTED, STATIC, MODE, INVOKER;
    private static final MethodHandle ELEMENT = MethodHandles.arrayElementGetter(int[].class);
    private static final Field FIELD;

    static {
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            FIELD = ReadsByTheJvm.class.getDeclaredField("x");
            VAR = lookup.findVarHandle(ReadsByTheJvm.class, "x", int.class);
            GETTER = lookup.findGetter(ReadsByTheJvm.class, "x", int.class);
            UNREFLECTED = lookup.unreflectGetter(FIELD);
            MODE = VAR.toMethodHandle(VarHandle.AccessMode.GET);
            INVOKER = MethodHandles.varHandleInvoker(VarHandle.AccessMode.GET, VAR.accessModeType(VarHandle.AccessMode.GET));
            STATIC = lookup.findStaticGetter(ReadsByTheJvm.class, "s", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private interface Read {
        int of(ReadsByTheJvm o) throws Throwable;
    }

    public static String varHandle() throws InterruptedException {
        return twice(o -> (int) VAR.get(o), false);
    }

    public static String getter() throws InterruptedException {
        return twice(o -> (int) GETTER.invokeExact(o), false);
    }

    public static String unreflected() throws InterruptedException {
        return twice(o -> (int) UNREFLECTED.invokeExact(o), false);
    }

    public static String staticGetter() throws InterruptedException {
        return twice(o -> (int) STATIC.invokeExact(), true);
    }

    public static String reflection() throws InterruptedException {
        return twice(FIELD::getInt, false);
    }

    public static String boxedReflection() throws InterruptedException {
        return twice(o -> (Integer) FIELD.get(o), false);
    }

    public static String varHandlesHandle() throws InterruptedException {
        return twice(o -> (int) MODE.invokeExact(o), false);
    }

    public static String varHandleInvoker() throws InterruptedException {
        return twice(o -> (int) INVOKER.invoke(VAR, o), false);
    }

    public static String element() throws InterruptedException {
        int[] a = new int[1];
        int[] seen = new int[2];
        Thread writer = new Thread(() -> a[0] = 1);
        Thread reader = new Thread(() -> {
            try {
                seen[0] = (int) ELEMENT.invokeExact(a, 0);
            } catch (Throwable e) {
                throw new AssertionError(e);
            }
            seen[1] = a[0];
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return seen[0] + " " + seen[1];
    }

    public static String arrayGet() throws InterruptedException {
        int[] a = new int[1];
        return race(() -> a[0] = 1, () -> (Integer) Array.get(a, 0), () -> a[0]);
    }

    public static String arrayGetInt() throws InterruptedException {
        int[] a = new int[1];
        return race(() -> a[0] = 1, () -> Array.getInt(a, 0), () -> a[0]);
    }

    public static String arrayGetByte() throws InterruptedException {
        byte[] a = new byte[1];
        return race(() -> a[0] = 1, () -> Array.getByte(a, 0), () -> a[0]);
    }

    public static String arrayGetChar() throws InterruptedException {
        char[] a = new char[1];
        return race(() -> a[0] = 1, () -> Array.getChar(a, 0), () -> a[0]);
    }

    public static String arrayGetShort() throws InterruptedException {
        short[] a = new short[1];
        return race(() -> a[0] = 1, () -> Array.getShort(a, 0), () -> a[0]);
    }

    public static String arrayGetLong() throws InterruptedException {
        long[] a = new long[1];
        return race(() -> a[0] = 1, () -> (int) Array.getLong(a, 0), () -> (int) a[0]);
    }

    public static String arrayGetFloat() throws InterruptedException {
        float[] a = new float[1];
        return race(() -> a[0] = 1, () -> (int) Array.getFloat(a, 0), () -> (int) a[0]);
    }

    public static String arrayGetDouble() throws InterruptedException {
        double[] a = new double[1];
        return race(() -> a[0] = 1, () -> (int) Array.getDouble(a, 0), () -> (int) a[0]);
    }

    public static String arrayGetBoolean() throws InterruptedException {
        boolean[] a = new boolean[1];
        return race(() -> a[0] = true, () -> Array.getBoolean(a, 0) ? 1 : 0, () -> a[0] ? 1 : 0);
    }

    /** What a synchronising method of the JDK's reads of an array it is given, then a read of the element. */
    public static String bySynchronising(String how) throws InterruptedException {
        char[] chars = {'0'};
        byte[] bytes = {'0'};
        Object[] objects = {"0"};
        String[] strings = {"0"};
        int[] sizes = {0};
        java.util.UUID ofZero = java.util.UUID.nameUUIDFromBytes(new byte[] {'0'});
        return switch (how) {
            case "StringBuffer.append" ->
                race(
                        () -> chars[0] = '1',
                        () -> new StringBuffer().append(chars).charAt(0) - '0',
                        () -> chars[0] - '0');
            case "StringBuffer.insert" ->
                race(
                        () -> chars[0] = '1',
                        () -> new StringBuffer().insert(0, chars, 0, 1).charAt(0) - '0',
                        () -> chars[0] - '0');
            case "Formatter.format" ->
                race(
                        () -> objects[0] = "1",
                        () -> new java.util.Formatter().format("%s", objects).toString().charAt(0) - '0',
                        () -> objects[0].equals("0") ? 0 : 1);
            case "UUID.nameUUIDFromBytes" ->
                race(
                        () -> bytes[0] = '1',
                        () -> java.util.UUID.nameUUIDFromBytes(bytes).equals(ofZero) ? 0 : 1,
                        () -> bytes[0] - '0');
            case "Paths.get" ->
                race(
                        () -> strings[0] = "1",
                        () -> java.nio.file.Paths.get("a", strings).endsWith("0") ? 0 : 1,
                        () -> strings[0].equals("0") ? 0 : 1);
            case "new Bidi" ->
                race(
                        () -> chars[0] = '\u05d0', // Hebrew, from right to left.
                        () -> new java.text.Bidi(chars, 0, null, 0, 1, java.text.Bidi.DIRECTION_LEFT_TO_RIGHT)
                                        .isLeftToRight()
                                ? 0
                                : 1,
                        () -> chars[0] == '0' ? 0 : 1);
            case "OutputStream.write" ->
                race(
                        () -> bytes[0] = '1',
                        () -> {
                            java.io.OutputStream out = new java.io.ByteArrayOutputStream();
                            out.write(bytes);
                            return out.toString().equals("0") ? 0 : 1;
                        },
                        () -> bytes[0] - '0');
            case "Array.newInstance" ->
                race(() -> sizes[0] = 1, () -> ((int[]) Array.newInstance(int.class, sizes)).length, () -> sizes[0]);
            default -> throw new IllegalArgumentException(how);
        };
    }

    private static String twice(Read first, boolean ofStatic) throws InterruptedException {
        ReadsByTheJvm o = new ReadsByTheJvm();
        int[] seen = new int[2];
        Thread writer = new Thread(() -> {
            if (ofStatic) {
                s = 1;
            } else {
                o.x = 1;
            }
        });
        Thread reader = new Thread(() -> {
            try {
                seen[0] = first.of(o);
            } catch (Throwable e) {
                throw new AssertionError(e);
            }
            seen[1] = ofStatic ? s : o.x;
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return seen[0] + " " + seen[1];
    }

    private static final VarHandle INTS = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.nativeOrder());
    private static final VarHandle BUFFER = MethodHandles.byteBufferViewVarHandle(int[].class, ByteOrder.nativeOrder());

    public static String arrayView() throws InterruptedException {
        byte[] a = new byte[8];
        MethodHandle get = INTS.toMethodHandle(VarHandle.AccessMode.GET);
        return race(() -> INTS.set(a, 4, 1), () -> (int) get.invokeExact(a, 4), () -> (int) INTS.get(a, 4));
    }

    public static String bufferView() throws InterruptedException {
        return ofBuffer(ByteBuffer.wrap(new byte[12], 4, 8).slice());
    }

    public static String directView() throws InterruptedException {
        return ofBuffer(ByteBuffer.allocateDirect(8));
    }

    private static String ofBuffer(ByteBuffer b) throws InterruptedException {
        MethodHandle get = BUFFER.toMethodHandle(VarHandle.AccessMode.GET);
        return race(() -> BUFFER.set(b, 4, 1), () -> (int) get.invokeExact(b, 4), () -> (int) BUFFER.get(b, 4));
    }

    /** Written, and read again, by the byte. */
    public static String viewThenByte() throws InterruptedException {
        byte[] a = new byte[8];
        MethodHandle get = INTS.toMethodHandle(VarHandle.AccessMode.GET);
        return race(() -> a[5] = 1, () -> (int) get.invokeExact(a, 4) == 0 ? 0 : 1, () -> a[5]);
    }

    private interface Reads {
        int get() throws Throwable;
    }

    private static String race(Runnable write, Reads first, Reads second) throws InterruptedException {
        int[] seen = new int[2];
        Thread writer = new Thread(write);
        Thread reader = new Thread(() -> {
            try {
                seen[0] = first.get();
                seen[1] = second.get();
            } catch (Throwable e) {
                throw new AssertionError(e);
            }
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return seen[0] + " " + seen[1];
    }
}
