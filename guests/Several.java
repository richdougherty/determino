import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Several buffers in one call, from a file and to it. */
public class Several {
    static ByteBuffer[] buffers(int... sizes) {
        ByteBuffer[] all = new ByteBuffer[sizes.length];
        for (int i = 0; i < sizes.length; i++) {
            all[i] = i % 2 == 0 ? ByteBuffer.allocate(sizes[i]) : ByteBuffer.allocateDirect(sizes[i]);
        }
        return all;
    }

    static String text(ByteBuffer[] all) {
        StringBuilder out = new StringBuilder();
        for (ByteBuffer b : all) {
            out.append('[');
            for (int i = 0; i < b.position(); i++) {
                out.append((char) b.get(i));
            }
            out.append(b.hasRemaining() ? "+" + b.remaining() + "]" : "]");
        }
        return out.toString();
    }

    public static void main(String[] args) throws IOException {
        Path path = Path.of(args.length > 0 ? args[0] : "/several");
        ByteBuffer[] parts = {ByteBuffer.wrap("one ".getBytes()), ByteBuffer.allocate(0), ByteBuffer.wrap("and two".getBytes())};
        try (FileChannel c = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            System.out.println("wrote " + c.write(parts) + ", at " + c.position() + ", left " + parts[2].remaining());
            parts[0].rewind();
            parts[2].position(3);
            System.out.println("wrote " + c.write(parts, 0, 2) + " of the first two");
            System.out.println("wrote " + c.write(parts, 1, 2) + " of the last two");
        }
        System.out.println(Files.readString(path));
        try (FileChannel c = FileChannel.open(path, StandardOpenOption.READ)) {
            ByteBuffer[] all = buffers(3, 5, 0, 4);
            System.out.println("read " + c.read(all) + " " + text(all) + ", at " + c.position());
            System.out.println("no room: " + c.read(all));
            all = buffers(2, 100, 7);
            System.out.println("read " + c.read(all) + " " + text(all) + ", at " + c.position());
            System.out.println("at the end: " + c.read(all) + ", with no room " + c.read(all, 0, 1));
            c.position(1000);
            System.out.println("behind it: " + c.read(all));
        }
        Files.delete(path);
    }
}
