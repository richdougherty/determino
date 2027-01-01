import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;

/** Places in a small file that take more than 32 bits. */
public class FarOffsets {
    public static void main(String[] args) throws IOException {
        Path file = Path.of("/tmp/short");
        Files.writeString(file, "ten bytes.");
        long far = 1L << 32;
        try (FileChannel c = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            System.out.println("read there: " + c.read(ByteBuffer.allocate(4), far));
            c.position(far + 3);
            System.out.println("read on from there: " + c.read(ByteBuffer.allocate(4)) + ", at " + c.position());
        }
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
            f.seek(far);
            System.out.println("one byte: " + f.read());
        }
        System.out.println(Files.size(file));
        if (args.length > 0) {
            try (FileChannel c = FileChannel.open(file, StandardOpenOption.WRITE)) {
                c.write(ByteBuffer.wrap(new byte[] { 1 }), far);
            }
            System.out.println("written: " + Files.size(file) + " " + Files.readAllBytes(file)[0]);
        }
    }
}
