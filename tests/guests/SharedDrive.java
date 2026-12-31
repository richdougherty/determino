import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** A checkpoint of a megabyte and a log's line of a few bytes, each forced to the drive by a thread of its own. */
public class SharedDrive {
    static void checkpoint() {
        write("/tmp/checkpoint", 1 << 20);
    }

    static void log() {
        write("/tmp/log", 100);
    }

    static void write(String path, int bytes) {
        try (FileChannel file = FileChannel.open(Path.of(path), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            file.write(ByteBuffer.allocate(bytes));
            long begun = System.nanoTime();
            file.force(false);
            System.out.println(path + " " + (System.nanoTime() - begun) / 100_000_000 + " tenths");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void main(String[] args) throws Exception {
        Thread checkpoint = new Thread(SharedDrive::checkpoint, "checkpoint");
        Thread log = new Thread(SharedDrive::log, "log");
        checkpoint.start();
        log.start();
        checkpoint.join();
        log.join();
    }
}
