import java.io.*;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.*;

/** What Windows says of a file beside its contents: read-only, hidden, no number, no links. */
public class Marks {
    interface Act {
        Object run() throws Exception;
    }

    static void tries(String name, Act a) {
        Object r;
        try {
            r = a.run();
        } catch (Exception e) {
            r = e;
        }
        System.out.println(name + ": " + r);
    }

    static Object marks(Path p) throws IOException {
        return Files.getAttribute(p, "dos:attributes");
    }

    public static void main(String[] args) throws Exception {
        Path a = Path.of("a.txt"), b = Path.of("b.txt"), folder = Files.createDirectory(Path.of("folder"));
        Files.writeString(a, "0123456789");
        Files.writeString(b, "b");
        System.out.println(marks(a) + " " + marks(folder));
        Files.setAttribute(a, "dos:hidden", true);
        tries("hidden", () -> Files.isWritable(a) + " " + Files.readString(a));
        System.out.println(a.toFile().setReadable(false) + " " + a.toFile().canRead() + " " + a.toFile().canExecute());
        System.out.println(b.toFile().setReadOnly() + " " + b.toFile().canWrite() + " " + Files.isWritable(b) + " " + marks(b));
        tries("write", () -> new FileOutputStream("b.txt"));
        tries("delete", () -> {
            Files.delete(b);
            return "gone";
        });
        tries("File.delete", () -> b.toFile().delete());
        tries("number", () -> Files.readAttributes(a, BasicFileAttributes.class).fileKey());
        tries("a link", () -> Files.readSymbolicLink(a));
        try (FileChannel c = FileChannel.open(a)) {
            MappedByteBuffer m = c.map(FileChannel.MapMode.READ_ONLY, 0, 5);
            System.out.println("loaded " + m.load().isLoaded());
        }
    }
}
