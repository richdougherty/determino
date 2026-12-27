import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileChannel.MapMode;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** A byte into /tmp/safe, made safe in one of Java's ways. */
public class Syncs {
    public static void main(String[] args) throws Exception {
        String name = "/tmp/safe";
        switch (args[0]) {
            case "sync" -> {
                try (FileOutputStream f = new FileOutputStream(name)) {
                    f.write('x');
                    f.getFD().sync();
                }
            }
            case "rwd" -> {
                try (RandomAccessFile f = new RandomAccessFile(name, "rwd")) {
                    f.write('x');
                }
            }
            case "mapped" -> {
                try (RandomAccessFile f = new RandomAccessFile(name, "rw")) {
                    MappedByteBuffer b = f.getChannel().map(MapMode.READ_WRITE, 0, 1);
                    b.put(0, (byte) 'x');
                    b.force();
                }
            }
            case "force" -> {
                try (FileChannel c = FileChannel.open(Path.of(name), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                    c.write(ByteBuffer.wrap(new byte[] {'x'}));
                    c.force(false);
                }
            }
        }
        System.out.println("safe");
    }
}
