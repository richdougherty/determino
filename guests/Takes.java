import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** One of several processes that take turns by the lock of a file, and count in memory that they all have mapped. */
public class Takes {
    public static void main(String[] args) throws Exception {
        try (FileChannel file = FileChannel.open(Path.of(args[0], "turns"),
                StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            MappedByteBuffer turns = file.map(FileChannel.MapMode.READ_WRITE, 0, 8);
            try (FileLock lock = file.lock(100, 1, false)) {
                turns.putInt(0, turns.getInt(0) + 1);
                System.out.println(args[1] + " has turn " + turns.getInt(0));
                if (args.length > 2) {
                    Thread.sleep(3_600_000);
                }
            }
        }
        System.out.println(args[1] + " is done");
    }
}
