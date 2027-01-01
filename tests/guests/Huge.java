import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** Arrays of more bytes than an int can count, of which hardly any element is used. */
public class Huge {
    static final VarHandle LONGS = MethodHandles.arrayElementVarHandle(long[].class);

    /** The offset of an element, counted as an int by mistake. */
    static long offset(int index) {
        return 16 + (index << 3);
    }

    public static void main(String[] args) {
        int length = Integer.MAX_VALUE - 2;
        long[] all = new long[length];
        int last = length - 1;
        all[last] = 7;
        LONGS.setVolatile(all, 1 << 29, 5L);
        System.out.println(all.length + " " + all[last] + " " + all[1 << 29] + " " + all[0] + " " + all[1 << 28]);
        System.out.println(offset(1 << 27) + " " + offset(1 << 28) + " " + offset(1 << 29));
        Object[] objects = new Object[1 << 30];
        objects[(1 << 30) - 1] = "the last";
        System.out.println(objects[objects.length - 1] + " " + objects[1]);
        byte[] bytes = new byte[Integer.MAX_VALUE - 2];
        bytes[bytes.length - 1] = 3;
        System.out.println(bytes[bytes.length - 1] + bytes[1]);
    }
}
