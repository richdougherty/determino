import java.lang.reflect.Field;
import sun.misc.Unsafe;

/** Two threads each, for the compiler: plain accesses by Unsafe, to a field, to the bytes of an array, outside the heap, and to
 * what may be anywhere. Every one has run once before, so that all names are found. */
public class Directly {
    abstract static class Direct extends Moves.Move {
        static final Unsafe U;
        static final long Y, V, BYTES = Unsafe.ARRAY_BYTE_BASE_OFFSET;

        static {
            try {
                Field f = Unsafe.class.getDeclaredField("theUnsafe");
                f.setAccessible(true);
                U = (Unsafe) f.get(null);
                Y = U.objectFieldOffset(Shapes.Shape.class.getDeclaredField("y"));
                V = U.objectFieldOffset(Shapes.Shape.class.getDeclaredField("v"));
            } catch (ReflectiveOperationException e) {
                throw new Error(e);
            }
        }

        final byte[] bytes = new byte[8];
        final long outside = U.allocateMemory(8);
        Object any = this;

        Direct() {
            U.putLong(outside, 0);
        }
    }

    /** A load of a field, then a store; and the other way about. */
    static final class Fields extends Direct {
        int a() { int i = x; U.putInt(this, Y, 1); return i; }
        int b() { int i = U.getInt(this, Y); x = 1; return i; }
        public static void main(String[] args) throws Exception { new Fields().run(new Fields()); }
    }

    static final class Bytes extends Direct {
        int a() { int i = x; U.putInt(bytes, BYTES + 4, 1); return i; }
        int b() { int i = U.getInt(bytes, BYTES + 4); x = 1; return i; }
        public static void main(String[] args) throws Exception { new Bytes().run(new Bytes()); }
    }

    static final class Outside extends Direct {
        int a() { int i = x; U.putInt(outside, 1); return i; }
        int b() { int i = U.getInt(outside); x = 1; return i; }
        public static void main(String[] args) throws Exception { new Outside().run(new Outside()); }
    }

    /** An element of the same array. */
    static final class BytesThenElement extends Direct {
        int a() { int i = U.getInt(bytes, BYTES + 4); bytes[0] = 1; return i; }
        int b() { int i = bytes[0]; U.putInt(bytes, BYTES + 4, 1); return i; }
        public static void main(String[] args) throws Exception { new BytesThenElement().run(new BytesThenElement()); }
    }

    /** One byte. */
    static final class Byte extends Direct {
        int a() { int i = U.getByte(bytes, BYTES); x = 1; return i; }
        int b() { int i = x; bytes[0] = 1; return i; }
        public static void main(String[] args) throws Exception { new Byte().run(new Byte()); }
    }

    static final class Volatile extends Direct {
        int a() { int i = U.getInt(this, V); x = 1; return i; }
        int b() { int i = x; v = 1; return i; }
        public static void main(String[] args) throws Exception { new Volatile().run(new Volatile()); }
    }

    /** Of an object of which nothing is known. */
    static final class LoadsAny extends Direct {
        int a() { int i = U.getInt(any, Y); x = 1; return i; }
        int b() { int i = x; y = 1; return i; }
        public static void main(String[] args) throws Exception { new LoadsAny().run(new LoadsAny()); }
    }

    static final class StoresAny extends Direct {
        int a() { int i = x; U.putInt(any, Y, 1); return i; }
        int b() { int i = y; x = 1; return i; }
        public static void main(String[] args) throws Exception { new StoresAny().run(new StoresAny()); }
    }

    /** A plain load before one of any place, and behind one. */
    static final class LoadThenAny extends Direct {
        int a() { y = 1; x = 1; return 0; }
        int b() { int i = x, j = U.getInt(any, Y); return 10 * j + i; }
        public static void main(String[] args) throws Exception { new LoadThenAny().run(new LoadThenAny()); }
    }

    static final class AnyThenLoad extends Direct {
        int a() { x = 1; y = 1; return 0; }
        int b() { int i = U.getInt(any, Y), j = x; return 10 * j + i; }
        public static void main(String[] args) throws Exception { new AnyThenLoad().run(new AnyThenLoad()); }
    }

    /** The third load may be the first one. */
    static final class OutsideAgain extends Direct {
        int a() { U.putInt(outside, 1); x = 1; return 0; }
        int b() { int i = U.getInt(outside), j = x, k = U.getInt(outside); return 100 * i + 10 * j + k; }
        public static void main(String[] args) throws Exception { new OutsideAgain().run(new OutsideAgain()); }
    }

    /** Waits by a plain load for what the other says, so many turns at most. */
    static final class Waits extends Direct {
        int a() {
            int i = 0;
            while (U.getInt(outside) == 0) {
                if (++i > 100) {
                    return 0;
                }
            }
            return 1;
        }
        int b() { U.putInt(outside, 1); return 1; }
        void run(Shapes.Shape first) throws Exception {
            U.putInt(((Direct) first).outside, 1);
            super.run(first);
        }
        public static void main(String[] args) throws Exception { new Waits().run(new Waits()); }
    }

    /** At no multiple of its size: two bytes, which the other loads the other way about. */
    static final class InParts extends Direct {
        int a() { U.putShort(bytes, BYTES + 1, (short) 0x101); return 0; }
        int b() { int i = bytes[2], j = bytes[1]; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new InParts().run(new InParts()); }
    }

    /** The first store may go, though another place is stored to before the second. */
    static final class WritesOver extends Direct {
        int a() { x = 1; U.putInt(outside, 1); x = 2; return 0; }
        int b() { int i = U.getInt(outside), j = x; return 10 * i + j; }
        public static void main(String[] args) throws Exception { new WritesOver().run(new WritesOver()); }
    }
}
