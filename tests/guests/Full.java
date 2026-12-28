import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileChannel.MapMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * A disk with room for just four pages of 4096 bytes: the second argument is a file whose end makes that so on a real
 * one, which is cut to nothing at the end. The first argument is a directory.
 */
public class Full {
    interface Does {
        Object it() throws IOException;
    }

    static void tries(String what, Does does) {
        try {
            System.out.println(what + ": " + does.it());
        } catch (IOException e) {
            System.out.println(what + ": " + e);
        }
    }

    static int writes(Path p, long at, int count) throws IOException {
        try (FileChannel c = FileChannel.open(p, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            return c.write(ByteBuffer.wrap(new byte[count]), at);
        }
    }

    public static void main(String[] args) throws IOException {
        Path in = Path.of(args[0]), a = in.resolve("a"), b = in.resolve("b"), c = in.resolve("c");
        // Three of the four pages, the last of them not whole.
        tries("a", () -> writes(a, 0, 10_000));
        // One page is left of the three that this wants.
        tries("b in part", () -> writes(b, 0, 10_000));
        tries("b again", () -> writes(b, 4096, 10));
        // Where there is a page there is room.
        tries("a's last page", () -> writes(a, 10_000, 2288));
        tries("a's next page", () -> writes(a, 12_287, 2));
        tries("a, over", () -> writes(a, 0, 12_288));
        tries("a's size", () -> Files.size(a));
        // Names and sizes take none.
        tries("a file with nothing in it", () -> Files.createFile(c).getFileName());
        tries("bytes in it", () -> writes(c, 0, 1));
        tries("longer", () -> {
            try (RandomAccessFile f = new RandomAccessFile(c.toFile(), "rw")) {
                f.setLength(1 << 20);
                return f.length();
            }
        });
        tries("mapped", () -> {
            try (FileChannel f = FileChannel.open(c, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                return f.map(MapMode.READ_WRITE, 1 << 20, 4096).capacity();
            }
        });
        tries("its size", () -> Files.size(c));
        tries("a directory", () -> Files.createDirectory(in.resolve("d")).getFileName());
        tries("a link", () -> Files.createSymbolicLink(in.resolve("l"), Path.of("a")).getFileName());
        tries("a copy", () -> Files.copy(b, in.resolve("e")).getFileName());
        tries("which is there", () -> Files.exists(in.resolve("e")));
        tries("another name", () -> Files.move(c, in.resolve("f")).getFileName());
        // A stream writes on until it can't.
        Files.delete(a);
        tries("a stream", () -> {
            try (OutputStream o = Files.newOutputStream(in.resolve("g"))) {
                o.write(new byte[20_000]);
                return "all";
            }
        });
        tries("what it left", () -> Files.size(in.resolve("g")));
        Files.delete(b);
        tries("now a directory", () -> Files.createDirectory(in.resolve("d")).getFileName());
        tries("and no more", () -> writes(in.resolve("h"), 0, 1));
        if (args.length > 1) {
            try (FileChannel f = FileChannel.open(Path.of(args[1]), StandardOpenOption.WRITE)) {
                f.truncate(0);
            }
        }
    }
}
