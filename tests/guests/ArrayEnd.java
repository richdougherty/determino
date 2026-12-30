import java.lang.reflect.Field;
import sun.misc.Unsafe;

/** Reads one int of an array of four through Unsafe: the one whose number is the argument. */
public class ArrayEnd {
    static final int[] NUMBERS = {1, 2, 3, 4};

    public static void main(String[] args) throws Exception {
        Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        Unsafe unsafe = (Unsafe) field.get(null);
        System.out.println(unsafe.getInt(NUMBERS, Unsafe.ARRAY_INT_BASE_OFFSET + 4L * Integer.parseInt(args[0])));
    }
}
