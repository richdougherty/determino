import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

/** What files outside seldom show. */
public class Seldom {
    public static void main(String[] args) throws Exception {
        Path f = Files.createTempFile("seldom", null);
        Files.writeString(f, "aaaa");
        // Mapped to be read first, and then to be written.
        try (var r = new RandomAccessFile(f.toFile(), "r"); var w = new RandomAccessFile(f.toFile(), "rw")) {
            var reads = r.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, 4);
            var writes = w.getChannel().map(FileChannel.MapMode.READ_WRITE, 0, 4);
            writes.put(0, (byte) 'Z');
            writes.force();
            System.out.println((char) reads.get(0) + " " + Files.readString(f));
        }
        System.out.println(Files.getOwner(f).getName().equals(System.getProperty("user.name")) + " " + Files.getOwner(Path.of("/")));
        // Two file systems, and each begins to count anew.
        for (String[] two : new String[][] {{"/", "/dev"}, {"/dev", "/dev"}, {"/proc", "/sys"}}) {
            Path a = Path.of(two[0]), b = Path.of(two[1]);
            if (Files.exists(a) && Files.exists(b)) System.out.println(Files.isSameFile(a, b));
        }
        f.toFile().setReadable(false);
        System.out.println(f.toFile().setLastModified(5000) + " " + Files.getLastModifiedTime(f).equals(FileTime.fromMillis(5000)));
        Files.delete(f);
        // It reads what it is given only when this program has ended.
        Process p = new ProcessBuilder("sh", "-c", "sleep 1; wc -c > " + args[0]).start();
        try (var to = p.getOutputStream()) {
            to.write(new byte[200_000]);
        } catch (IOException e) {
            System.out.println(e);
        }
    }
}
