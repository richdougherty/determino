import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static java.nio.file.StandardOpenOption.*;
import static java.nio.file.StandardWatchEventKinds.*;

/**
 * After which step of what is done with a file its directory's WatchService tells something: each step waits for the events
 * before the next. What a real Linux 6.18 and a real Windows Server 2025 told is in the two expected files.
 */
public class WatchedSteps {
    interface Deed { void on() throws Exception; }

    static final WatchEvent.Kind<?>[] ALL = {ENTRY_CREATE, ENTRY_MODIFY, ENTRY_DELETE};
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    static final long QUIET = System.getProperty("os.name").startsWith("Mac") ? 11_000 : 1_000;
    static final Path TOP = make();
    static WatchService w;
    static int made;

    static Path make() {
        try {
            return Files.createTempDirectory("steps").toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void main(String[] args) throws Exception {
        channel();
        openOnly();
        below(false);
        if (WINDOWS) {
            below(true);
        }
        openWhileDeleted();
        itselfGone();
        attributes();
        renamed();
    }

    static Path watched(String what, WatchEvent.Modifier... modifiers) throws Exception {
        System.out.println((made == 0 ? "" : "\n") + what);
        Path d = Files.createDirectory(TOP.resolve("d" + ++made));
        w = d.getFileSystem().newWatchService();
        d.register(w, ALL, modifiers);
        Thread.sleep(300);
        return d;
    }

    static void step(String what, Deed deed) throws Exception {
        String failed = "";
        try {
            deed.on();
        } catch (Exception e) {
            failed = " (" + e.toString().replace(TOP.toString(), "<dir>") + ")";
        }
        // Which events come with one key, and how many are counted as one, depends on who gets to run when.
        Map<String, Integer> events = new LinkedHashMap<>();
        String end = "";
        for (WatchKey k; end.isEmpty() && (k = w.poll(QUIET, TimeUnit.MILLISECONDS)) != null; ) {
            List<WatchEvent<?>> all = k.pollEvents();
            all.forEach(e -> events.merge(e.kind() + " " + e.context() + " x", e.count(), Integer::sum));
            if (!k.reset()) {
                end = (all.isEmpty() ? "a key without events" : "") + " (reset: false)";
            }
        }
        StringJoiner told = new StringJoiner(", ");
        events.forEach((e, n) -> told.add(e + n));
        System.out.println("  " + what + failed + ": " + (end + told).replaceAll("^$", "nothing"));
    }

    static void channel() throws Exception {
        Path f = watched("a channel, open throughout").resolve("f");
        FileChannel[] c = new FileChannel[1];
        step("open, which creates it", () -> c[0] = FileChannel.open(f, CREATE, READ, WRITE));
        step("write 5 bytes", () -> c[0].write(ByteBuffer.allocate(5)));
        step("write the same over them", () -> c[0].write(ByteBuffer.allocate(5), 0));
        step("write 5 at the end", () -> c[0].write(ByteBuffer.allocate(5), 5));
        step("write 5000 at the end", () -> c[0].write(ByteBuffer.allocate(5000), 10));
        step("force(true)", () -> c[0].force(true));
        step("write over 5 bytes", () -> c[0].write(ByteBuffer.wrap(new byte[] {1, 2, 3, 4, 5}), 0));
        step("force(false)", () -> c[0].force(false));
        step("read", () -> c[0].read(ByteBuffer.allocate(5), 0));
        step("truncate to 3", () -> c[0].truncate(3));
        step("close", () -> c[0].close());
        w.close();
    }

    static void openOnly() throws Exception {
        Path f = watched("opened without a write").resolve("f");
        FileChannel[] c = new FileChannel[1];
        step("create it", () -> Files.write(f, new byte[10]));
        step("open to write", () -> c[0] = FileChannel.open(f, WRITE));
        step("close", () -> c[0].close());
        step("open to read", () -> c[0] = FileChannel.open(f, READ));
        step("read", () -> c[0].read(ByteBuffer.allocate(5)));
        step("close", () -> c[0].close());
        step("open to write, emptied", () -> c[0] = FileChannel.open(f, WRITE, TRUNCATE_EXISTING));
        step("close", () -> c[0].close());
        w.close();
    }

    static void below(boolean tree) throws Exception {
        Path d = watched("in directories below" + (tree ? ", with FILE_TREE" : ""), tree ? new WatchEvent.Modifier[] {com.sun.nio.file.ExtendedWatchEventModifier.FILE_TREE} : new WatchEvent.Modifier[0]);
        Path sub = d.resolve("sub"), deep = sub.resolve("deep");
        step("create sub", () -> Files.createDirectory(sub));
        step("create sub/f", () -> Files.createFile(sub.resolve("f")));
        step("write to sub/f", () -> Files.write(sub.resolve("f"), new byte[5]));
        step("rename sub/f to sub/g", () -> Files.move(sub.resolve("f"), sub.resolve("g")));
        step("delete sub/g", () -> Files.delete(sub.resolve("g")));
        step("create sub/deep", () -> Files.createDirectory(deep));
        step("write a new sub/deep/f", () -> Files.write(deep.resolve("f"), new byte[5]));
        step("move sub/deep/f up to the watched one", () -> Files.move(deep.resolve("f"), d.resolve("f")));
        step("delete sub/deep", () -> Files.delete(deep));
        step("delete sub", () -> Files.delete(sub));
        w.close();
    }

    static void openWhileDeleted() throws Exception {
        Path f = watched("deleted while a channel has it open").resolve("f");
        FileChannel[] c = new FileChannel[1];
        step("create it", () -> Files.write(f, new byte[10]));
        step("open to read and write", () -> c[0] = FileChannel.open(f, READ, WRITE));
        step("delete", () -> Files.delete(f));
        step("write", () -> c[0].write(ByteBuffer.allocate(5)));
        step("create another by its name", () -> Files.createFile(f));
        step("close", () -> c[0].close());
        w.close();
    }

    static void itselfGone() throws Exception {
        Path d = watched("the watched directory with a file in it");
        step("create f", () -> Files.createFile(d.resolve("f")));
        step("delete f", () -> Files.delete(d.resolve("f")));
        step("delete the directory", () -> Files.delete(d));
        step("make it again", () -> Files.createDirectory(d));
        w.close();
    }

    static void attributes() throws Exception {
        Path f = watched("attributes").resolve("f");
        step("create it", () -> Files.write(f, new byte[10]));
        step("set the time", () -> Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000_000L)));
        step("set the same time", () -> Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000_000L)));
        if (WINDOWS) {
            step("hide it", () -> Files.setAttribute(f, "dos:hidden", true));
            step("hide it again", () -> Files.setAttribute(f, "dos:hidden", true));
            step("write a user attribute", () -> Files.setAttribute(f, "user:a", ByteBuffer.wrap(new byte[] {1})));
        } else {
            step("set its permissions", () -> Files.setPosixFilePermissions(f, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")));
        }
        w.close();
    }

    static void renamed() throws Exception {
        Path d = watched("renamed"), f = d.resolve("f"), g = d.resolve("g"), h = d.resolve("h");
        step("create f", () -> Files.write(f, new byte[1]));
        step("create g", () -> Files.write(g, new byte[1]));
        step("f over g", () -> Files.move(f, g, StandardCopyOption.REPLACE_EXISTING));
        step("create h", () -> Files.write(h, new byte[1]));
        step("g over h, at once", () -> Files.move(g, h, StandardCopyOption.ATOMIC_MOVE));
        if (WINDOWS) {
            step("another case of the name", () -> Files.move(h, d.resolve("H")));
        }
        w.close();
    }
}
