import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Saves a report of two pages and says so. With "careful" it writes on until all of it is there. The other way is a common
 * mistake: a disk that fills up lets a write do a part, and only the next one fails.
 */
public class Reports {
    public static void main(String[] args) throws IOException {
        Path report = Path.of("/data/report");
        Files.createDirectories(report.getParent());
        ByteBuffer bytes = ByteBuffer.wrap("x".repeat(6000).getBytes());
        try (FileChannel out = FileChannel.open(report, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            do {
                out.write(bytes);
            } while (args.length > 0 && bytes.hasRemaining());
            out.force(true);
        }
        System.out.println("saved");
    }
}
