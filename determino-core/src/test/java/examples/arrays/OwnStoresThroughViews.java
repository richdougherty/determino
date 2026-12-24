package examples.arrays;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

/**
 * One thread stores into arrays it handed to the JDK earlier, or reaches them some way the model doesn't see, then
 * reads or writes them through that: a list over the array, a heap buffer wrapping it (also given to a channel), a
 * lazy stream, a byte-view VarHandle, an unaligned {@code Unsafe} access. Each must see the thread's own stores, and
 * a store the thread made before a write through the view must not land on top of it later. Under TSO the stores may
 * still be in the thread's store buffer. Prints {@link #EXPECTED}.
 */
public class OwnStoresThroughViews {
    public static final String EXPECTED = "z xyz 1 1 3 5 hi 1 7 458752 327689 ok";

    static final VarHandle LONGS = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);
    static final sun.misc.Unsafe U;
    static final long INTS;

    static {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            U = (sun.misc.Unsafe) f.get(null);
            INTS = U.arrayBaseOffset(int[].class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public static void main(String[] args) throws Exception {
        StringBuilder out = new StringBuilder();
        // A list over an array: read, then sorted in place.
        String[] a = {"a", "b", "c"};
        List<String> list = Arrays.asList(a);
        a[0] = "z";
        out.append(list.get(0));
        a[1] = "y";
        a[2] = "x";
        list.sort(null);
        out.append(' ').append(a[0]).append(a[1]).append(a[2]);
        // A heap buffer over a byte[]: read; written over an older store; read through the array again.
        byte[] b = new byte[4];
        ByteBuffer bb = ByteBuffer.wrap(b);
        b[0] = 1;
        out.append(' ').append(bb.get(0));
        b[1] = 2;
        bb.put(1, (byte) 1);
        out.append(' ').append(b[1]);
        bb.put(2, (byte) 2);
        b[2] = 3;
        out.append(' ').append(bb.get(2));
        // A lazy stream over an int[].
        int[] counts = new int[2];
        IntStream sum = Arrays.stream(counts);
        counts[0] = 5;
        out.append(' ').append(sum.sum());
        // A char buffer over a char[], as a CharSequence.
        char[] chars = new char[2];
        CharSequence seq = CharBuffer.wrap(chars);
        chars[0] = 'h';
        chars[1] = 'i';
        out.append(' ').append(seq.toString());
        // Byte views: read over a store; written over one.
        byte[] v = new byte[16];
        v[0] = 1;
        out.append(' ').append((long) LONGS.get(v, 0));
        v[8] = 5;
        LONGS.set(v, 8, 7L);
        out.append(' ').append(v[8]);
        // Unaligned Unsafe: read over a store; written over one.
        int[] w = new int[4];
        w[1] = 7;
        out.append(' ').append(U.getInt(w, INTS + 2));
        w[2] = 0x00090009;
        U.putInt(w, INTS + 10, 0x00050005);
        out.append(' ').append(w[2]);
        // A heap buffer handed to a channel.
        byte[] data = new byte[2];
        ByteBuffer src = ByteBuffer.wrap(data);
        data[0] = 'o';
        data[1] = 'k';
        try (FileChannel ch = FileChannel.open(Path.of("/views"), StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.READ)) {
            ch.write(src);
            ByteBuffer back = ByteBuffer.allocate(2);
            ch.read(back, 0);
            out.append(' ').append(new String(back.array(), java.nio.charset.StandardCharsets.US_ASCII));
        }
        System.out.println(out);
    }
}
