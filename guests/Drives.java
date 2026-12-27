import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileChannel.MapMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * A drive that refuses each page of 4096 bytes that begins with "BAD!", and what programs are told of it. The argument is
 * a directory there.
 */
public class Drives {
    interface Does {
        Object it() throws IOException;
    }

    static final int PAGE = 4096;

    static void tries(String what, Does does) {
        try {
            System.out.println(what + ": " + does.it());
        } catch (IOException e) {
            System.out.println(what + ": " + e);
        }
    }

    static ByteBuffer page(String text) {
        ByteBuffer b = ByteBuffer.allocate(PAGE);
        b.put(text.getBytes()).rewind();
        return b;
    }

    static FileChannel open(Path p, StandardOpenOption... more) throws IOException {
        FileChannel c = FileChannel.open(p, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        if (c.size() == 0) {
            c.write(page("good"), 0);
            c.force(true);
        }
        if (more.length > 0) {
            c.close();
            return FileChannel.open(p, StandardOpenOption.WRITE, more[0]);
        }
        return c;
    }

    static void force(String what, FileChannel c) {
        tries(what, () -> {
            c.force(false);
            return "forced";
        });
    }

    public static void main(String[] args) throws IOException {
        Path in = Path.of(args[0]);
        try (FileChannel a = open(in.resolve("a")); FileChannel b = open(in.resolve("a"))) {
            a.write(page("BAD!"), 0);
            force("a", a);
            force("a again", a);
            force("b, open since before", b);
            force("b again", b);
            try (FileChannel c = open(in.resolve("a"))) {
                force("c, opened later", c);
            }
            // Its page isn't on its way any more; another write brings all of it there.
            a.write(ByteBuffer.wrap("BAD!".getBytes()), PAGE);
            force("a new page", a);
            a.write(ByteBuffer.wrap("fine".getBytes()), PAGE);
            force("the same page, other contents", a);
        }
        try (FileChannel d = open(in.resolve("d"), StandardOpenOption.DSYNC)) {
            tries("a write that forces", () -> d.write(page("BAD!"), 0));
            tries("and one more", () -> d.write(page("fine"), PAGE));
        }
        try (RandomAccessFile f = new RandomAccessFile(in.resolve("f").toFile(), "rw")) {
            f.write("BAD!".getBytes());
            tries("by its descriptor", () -> {
                f.getFD().sync();
                return "synced";
            });
        }
        try (FileChannel m = open(in.resolve("m"))) {
            MappedByteBuffer map = m.map(MapMode.READ_WRITE, 0, PAGE);
            map.put(0, "BAD!".getBytes());
            try {
                map.force();
                System.out.println("mapped: forced");
            } catch (Exception e) {
                System.out.println("mapped: " + e);
            }
            force("its channel", m);
        }
        for (String name : new String[] {"a", "d", "f", "m"}) {
            byte[] all = Files.readAllBytes(in.resolve(name));
            StringBuilder out = new StringBuilder(name + " as programs see it:");
            for (int i = 0; i < all.length; i += PAGE) {
                out.append(' ').append(new String(all, i, 4));
            }
            System.out.println(out);
        }
    }
}
