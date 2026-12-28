import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.AsynchronousFileChannel;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.List;

/** Files of the computer that it runs on, by each of Java's ways to them. */
public class Disk {
    interface Act {
        Object act() throws Exception;
    }

    static void tells(String what, Act a) {
        try {
            System.out.println(what + ": " + a.act());
        } catch (Exception e) {
            System.out.println(what + ": " + e.getClass().getName());
        }
    }

    public static void main(String[] args) throws Exception {
        Path in = Files.createTempDirectory(Path.of("."), "disk"), f = in.resolve("a");
        Files.write(f, List.of("one", "two", "three"));
        Files.write(f, "more\n".getBytes(), StandardOpenOption.APPEND);
        System.out.println(Files.readAllLines(f) + " " + Files.size(f));
        try (RandomAccessFile r = new RandomAccessFile(f.toFile(), "rw")) {
            r.seek(4);
            r.write('T');
            r.setLength(8);
            System.out.println(r.length() + " " + r.getFilePointer());
            MappedByteBuffer m = r.getChannel().map(FileChannel.MapMode.READ_WRITE, 0, 8);
            m.put(0, (byte) 'O');
            m.force();
            r.seek(1);
            r.write('N');
            System.out.println((char) m.get(4) + " " + (char) m.get(1));
        }
        System.out.println(Files.readString(f));
        Files.createDirectories(in.resolve("x/y/z"));
        Files.copy(f, in.resolve("x/b"));
        Files.move(in.resolve("x/b"), in.resolve("x/c"));
        Path link = Files.createSymbolicLink(in.resolve("l"), Path.of("a"));
        System.out.println(Files.readSymbolicLink(link) + " " + Files.isSymbolicLink(link) + " " + link.toRealPath().getFileName());
        Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-r-----"));
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000_000L));
        System.out.println(PosixFilePermissions.toString(Files.getPosixFilePermissions(f)) + " " + f.toFile().lastModified());
        tells("not there", () -> Files.readString(in.resolve("none")));
        tells("not empty", () -> Files.deleteIfExists(in.resolve("x")));
        tells("a directory", () -> new FileInputStream(in.toFile()));
        tells("transfer", () -> {
            Path from = Files.write(in.resolve("from"), new byte[300_000]), to = in.resolve("to");
            try (FileChannel i = FileChannel.open(from);
                    FileChannel o = FileChannel.open(to, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                i.transferTo(0, 300_000, o);
            }
            return Files.size(to);
        });
        tells("asynchronous", () -> {
            try (var c = AsynchronousFileChannel.open(f, StandardOpenOption.WRITE)) {
                return c.write(ByteBuffer.allocate(77), 0).get();
            }
        });
        tells("lock", () -> {
            try (FileChannel c = FileChannel.open(f, StandardOpenOption.WRITE); FileLock l = c.lock()) {
                return l.isValid();
            }
        });
        tells("space", () -> Files.getFileStore(in).getTotalSpace() > 0);
        try (var all = Files.walk(in)) {
            List<Path> last = all.sorted(Comparator.reverseOrder()).toList();
            System.out.println(last.size());
            for (Path p : last) {
                Files.delete(p);
            }
        }
        System.out.println(Files.exists(in));
    }
}
