import java.nio.channels.FileChannel;
import java.nio.file.*;

/** Root gives a file to somebody else, and syncs it after that. */
public class GivesAway {
    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0]);
        Files.setAttribute(file, "unix:uid", 7);
        Files.setAttribute(file, "unix:gid", 8);
        try (FileChannel c = FileChannel.open(file, StandardOpenOption.WRITE)) {
            c.force(true);
        }
    }
}
