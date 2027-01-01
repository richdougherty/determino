import java.lang.reflect.Field;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import sun.misc.Unsafe;

/** One thread writes and then another reads: between them is a flag outside the heap, or the initialization of a class. */
public class OrderedOutside {
    static final Unsafe U = unsafe();
    static int before, seen;
    static long at;
    static boolean isPlain;

    static class Begins {
        static int value;

        static {
            // Not a lambda: that would be a method of this class, and wait for it.
            Thread reader = new Thread(OrderedOutside::copies);
            reader.start();
            before = 1;
            value = 2;
        }
    }

    static class Ends {
        static int[] value;

        static {
            value = new int[] {3};
        }
    }

    static Unsafe unsafe() {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    static void copies() {
        seen = before;
    }

    static void writes() {
        before = 1;
        if (isPlain) {
            U.putInt(at, 1);
        } else {
            U.putIntVolatile(null, at, 1);
        }
    }

    static void reads() {
        int flag = isPlain ? U.getInt(at) : U.getIntVolatile(null, at);
        seen = before + flag;
    }

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "initializer" -> {
                int value = Begins.value;
                System.out.println(value);
                return;
            }
            case "initialized" -> {
                Thread user = new Thread(() -> seen = Ends.value.length);
                user.start();
                int first = Ends.value[0];
                user.join();
                System.out.println(first + seen);
                return;
            }
            case "mapped" -> {
                try (FileChannel c = FileChannel.open(Path.of("/flag"), StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                    MappedByteBuffer b = c.map(FileChannel.MapMode.READ_WRITE, 0, 8);
                    Field address = java.nio.Buffer.class.getDeclaredField("address");
                    at = U.getLong(b, U.objectFieldOffset(address));
                }
            }
            default -> at = U.allocateMemory(8);
        }
        isPlain = args[0].equals("plain");
        Thread writer = new Thread(OrderedOutside::writes), reader = new Thread(OrderedOutside::reads);
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        System.out.println(seen);
    }
}
