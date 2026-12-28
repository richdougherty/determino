import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.zip.CRC32C;

/** Memory in bytes: numbers that lie across others, in arrays, in buffers and outside the heap. */
public class Bytes {
    static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.nativeOrder());
    static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);
    static final VarHandle SHORTS = MethodHandles.arrayElementVarHandle(short[].class);

    static class Packed implements Cloneable {
        byte b = -1;
        long l = Long.MIN_VALUE + 7;
        short s = -2;
        double d = -0.5;
        char c = '\uffff';
        Object o = "o";
        boolean z = true;
        float f = 1.25f;
        int i = -3;

        public String toString() {
            return b + " " + l + " " + s + " " + d + " " + (int) c + " " + o + " " + z + " " + f + " " + i;
        }

        Packed copy() throws CloneNotSupportedException {
            return (Packed) clone();
        }
    }

    static void views() {
        byte[] b = new byte[24];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) (i * 37);
        }
        System.out.println((int) INT.get(b, 0) + " " + (int) INT.get(b, 3) + " " + (long) LONG.get(b, 5));
        INT.set(b, 9, 0x80818283);
        LONG.set(b, 13, -2L);
        System.out.println(Arrays.toString(b));
        System.out.println((long) LONG.get(b, 8));
        short[] s = {1, -1, 3};
        System.out.println(SHORTS.compareAndSet(s, 1, (short) -1, (short) -7) + " " + (short) SHORTS.getAndAdd(s, 2, (short) -5));
        System.out.println(Arrays.toString(s));
        try {
            int no = (int) INT.get(b, 21);
        } catch (IndexOutOfBoundsException e) {
            System.out.println("out of bounds");
        }
    }

    static void buffer(ByteBuffer b) {
        b.putLong(0x0102030405060708L).put((byte) -1).putInt(-2).putChar('x').putDouble(1.5);
        b.order(ByteOrder.LITTLE_ENDIAN).putInt(3, 0x11223344);
        b.flip();
        byte[] all = new byte[b.remaining()];
        b.get(all);
        System.out.println(b.isDirect() + " " + Arrays.toString(all));
        b.rewind();
        System.out.println(b.getLong() + " " + b.get() + " " + b.getInt() + " " + b.getShort() + " " + b.getLong(7));
        ByteBuffer to = ByteBuffer.allocateDirect(40);
        b.rewind();
        to.put(b).flip();
        System.out.println(to.asLongBuffer().get(1) + " " + to.equals(b.rewind()) + " " + to.hashCode());
    }

    /** Many numbers at once whose bytes go the other way: at places that are multiples of their size and at others, and over themselves. */
    static void swapped(ByteBuffer b) {
        for (int from = 0; from < 2; from++) {
            b.clear().position(from);
            short[] s = {1, -2, 0x1234, Short.MIN_VALUE, 5};
            b.slice().asShortBuffer().put(s).flip().get(s);
            int[] i = {1, -2, 0x12345678, Integer.MIN_VALUE};
            b.position(from + 12);
            b.slice().asIntBuffer().put(i).flip().get(i);
            long[] l = {1, -2, 0x123456789abcdef0L, Long.MIN_VALUE};
            b.position(from + 32);
            b.slice().asLongBuffer().put(l).flip().get(l);
            byte[] all = new byte[b.capacity()];
            b.clear().get(all);
            System.out.println(Arrays.toString(all) + Arrays.toString(s) + Arrays.toString(i) + Arrays.toString(l));
        }
        for (int[] move : new int[][] {{0, 4}, {4, 0}, {0, 0}, {8, 5}, {5, 8}, {0, 32}}) {
            for (int n = 0; n < b.capacity(); n++) {
                b.put(n, (byte) n);
            }
            ByteBuffer from = b.duplicate().order(ByteOrder.LITTLE_ENDIAN).clear().position(move[0]).slice().order(ByteOrder.LITTLE_ENDIAN);
            b.clear().position(move[1]);
            b.slice().asIntBuffer().put(0, from.asIntBuffer(), 0, 6);
            byte[] all = new byte[b.capacity()];
            b.clear().get(all);
            System.out.println(Arrays.toString(all));
        }
    }

    public static void main(String[] args) throws Exception {
        Packed p = new Packed();
        System.out.println(p);
        System.out.println(p.copy());
        views();
        buffer(ByteBuffer.allocate(40));
        buffer(ByteBuffer.allocateDirect(40));
        swapped(ByteBuffer.allocateDirect(66));
        swapped(ByteBuffer.allocate(66));
        for (int n : new int[] {0, 1, 7, 8, 9, 100}) {
            byte[] of = new byte[n + 3];
            Arrays.fill(of, (byte) 0xc5);
            CRC32C crc = new CRC32C();
            crc.update(of, 3, n);
            System.out.println(Long.toHexString(crc.getValue()));
        }
        long[] longs = {1, 2, 3, 4, 5};
        System.arraycopy(longs, 0, longs, 1, 4);
        System.out.println(Arrays.toString(longs) + Arrays.equals(longs, longs.clone()) + Arrays.hashCode(longs));
        System.out.println(Arrays.mismatch(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9}, new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 7}));
    }
}
