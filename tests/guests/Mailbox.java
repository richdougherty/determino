import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.channels.FileChannel.MapMode;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Two processes with one mapped file: one writes data and then a flag, the other reads the flag and then the data. */
public class Mailbox {
    static final VarHandle INT = MethodHandles.byteBufferViewVarHandle(int[].class, ByteOrder.nativeOrder());

    public static void main(String[] args) throws Exception {
        try (FileChannel c = FileChannel.open(Path.of("/data/mail"), StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            ByteBuffer b = c.map(MapMode.READ_WRITE, 0, 4096);
            // Whatever the two methods name has been linked.
            read(b, false);
            read(b, true);
            switch (args[0]) {
                case "write" -> write(b);
                case "read" -> System.out.println(read(b, false));
                case "acquire" -> System.out.println(read(b, true));
                default -> throw new IllegalArgumentException(args[0]);
            }
        }
    }

    static void write(ByteBuffer b) {
        INT.set(b, 0, 1);
        INT.setRelease(b, 64, 1);
    }

    static int read(ByteBuffer b, boolean acquires) {
        int flag = acquires ? (int) INT.getAcquire(b, 64) : (int) INT.get(b, 64);
        int data = (int) INT.get(b, 0);
        return 10 * flag + data;
    }
}
