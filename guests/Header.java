import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

/** A page that is written over in place, with a count at its beginning and the same at its end. */
public class Header {
    static final Path FILE = Path.of("/header");

    static void write(FileChannel file, int count) throws Exception {
        byte[] page = new byte[4096];
        Arrays.fill(page, (byte) count);
        file.write(ByteBuffer.wrap(page), 0);
        file.force(true);
        System.out.println("safe: " + count);
    }

    public static void main(String[] args) throws Exception {
        if (Files.exists(FILE)) {
            byte[] page = Files.readAllBytes(FILE);
            System.out.println("found " + page[0] + " and " + page[page.length - 1]);
            return;
        }
        try (FileChannel file = FileChannel.open(FILE, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            write(file, 1);
            write(file, 2);
        }
    }
}
