import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileChannel.MapMode;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** What becomes of the pages of a file of 8192 noughts that is mapped. */
public class Pages {
    static final VarHandle INT = MethodHandles.byteBufferViewVarHandle(int[].class, ByteOrder.nativeOrder());

    public static void main(String[] args) throws Exception {
        try (FileChannel c = FileChannel.open(Path.of("/data/pages"), StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            MappedByteBuffer b = c.map(MapMode.READ_WRITE, 0, 8192);
            switch (args[0]) {
                // Both are stored, and one is made safe.
                case "force" -> {
                    b.put(0, (byte) 1);
                    b.put(4096, (byte) 1);
                    b.force(0, 1);
                    System.out.println("forced");
                }
                case "cut" -> {
                    b.put(200, (byte) 1);
                    c.truncate(100);
                    System.out.println("in its last page " + b.get(200));
                    System.out.println("after that " + b.get(5000));
                }
                // Two processes do this.
                case "meet" -> {
                    INT.getAndAdd((ByteBuffer) b, 0, 1);
                    while ((int) INT.getVolatile((ByteBuffer) b, 0) < 2) Thread.sleep(1);
                    System.out.println("both are here");
                }
            }
        }
    }
}
