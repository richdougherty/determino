import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileChannel.MapMode;
import java.nio.channels.NonWritableChannelException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** A file as memory: what is stored there is in the file, and what is written to the file is there. */
public class Mapped {
    static String text(MappedByteBuffer b, int from, int count) {
        byte[] all = new byte[count];
        b.get(from, all);
        return new String(all).replace('\0', '.');
    }

    public static void main(String[] args) throws Exception {
        Path path = Path.of(args.length > 0 ? args[0] : "mapped");
        Files.writeString(path, "a file as it was");
        try (RandomAccessFile f = new RandomAccessFile(path.toFile(), "rw"); FileChannel c = f.getChannel()) {
            MappedByteBuffer all = c.map(MapMode.READ_WRITE, 0, 24);
            System.out.println("as long as is mapped: " + c.size() + " " + text(all, 0, 24));
            all.put(2, "FILE".getBytes());
            System.out.println("read: " + Files.readString(path).replace('\0', '.'));
            c.write(ByteBuffer.wrap("is now".getBytes()), 10);
            System.out.println("there: " + text(all, 0, 24));

            MappedByteBuffer other = c.map(MapMode.READ_ONLY, 7, 9);
            MappedByteBuffer copy = c.map(MapMode.PRIVATE, 0, 16);
            all.putInt(8, 0x21212121);
            copy.put(0, (byte) '?');
            System.out.println("another: " + text(other, 0, 9) + ", a copy: " + text(copy, 0, 1));
            System.out.println("the file: " + Files.readString(path).replace('\0', '.'));
            all.force(3, 5);
            System.out.println("loaded: " + all.load().isLoaded());

            f.setLength(30);
            f.seek(24);
            f.write("behind".getBytes());
            MappedByteBuffer more = c.map(MapMode.READ_ONLY, 20, 10);
            System.out.println("more: " + text(more, 0, 10));
        }
        try (FileChannel c = FileChannel.open(path, StandardOpenOption.READ)) {
            c.map(MapMode.READ_WRITE, 0, 1);
        } catch (NonWritableChannelException e) {
            System.out.println("only to read");
        }
        try (FileChannel c = FileChannel.open(path, StandardOpenOption.READ)) {
            MappedByteBuffer b = c.map(MapMode.READ_ONLY, 0, 6);
            c.close();
            Files.delete(path);
            System.out.println("without a name: " + text(b, 0, 6));
        }
    }
}
