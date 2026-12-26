import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** java.nio.file's files, and FileChannel. */
public class Paths {
    static void fails(String what, IOException e) {
        System.out.println(what + ": " + e.getClass().getName() + ": " + e.getMessage());
    }

    public static void main(String[] args) throws IOException {
        Path dir = Path.of("/tmp/paths");
        Files.createDirectory(dir);
        Path a = dir.resolve("a");
        Files.writeString(a, "one\ntwo\n");
        Files.write(a, List.of("three"), StandardOpenOption.APPEND);
        System.out.println(Files.readAllLines(a) + " " + Files.size(a) + " " + Files.exists(a) + " " + Files.isDirectory(a));
        System.out.println(Files.isRegularFile(a) + " " + Files.readAllBytes(a).length + " " + Files.isReadable(a));

        Path b = dir.resolve("b");
        Files.copy(a, b);
        System.out.println(Files.readString(b).equals(Files.readString(a)));
        try {
            Files.copy(a, b);
        } catch (IOException e) {
            fails("copy", e);
        }
        Files.move(b, a, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        System.out.println(Files.exists(b) + " " + Files.notExists(b));
        Files.createDirectories(dir.resolve("x/y"));
        Files.createLink(dir.resolve("x/y/l"), a);

        List<String> names = new ArrayList<>();
        try (DirectoryStream<Path> all = Files.newDirectoryStream(dir)) {
            for (Path p : all) names.add(p.getFileName().toString());
        }
        Collections.sort(names);
        System.out.println(names);
        try {
            Files.delete(dir);
        } catch (IOException e) {
            fails("delete", e);
        }
        try {
            Files.readString(dir.resolve("nope"));
        } catch (IOException e) {
            fails("absent", e);
        }
        try {
            Files.createDirectory(dir);
        } catch (IOException e) {
            fails("there", e);
        }
        Files.setLastModifiedTime(a, FileTime.fromMillis(86_400_123));
        System.out.println(Files.getLastModifiedTime(a).toMillis());
        System.out.println(dir.resolve("x/../a").toRealPath());

        try (FileChannel ch = FileChannel.open(dir.resolve("c"), StandardOpenOption.CREATE_NEW,
                StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            ByteBuffer out = ByteBuffer.allocate(16);
            out.putInt(0x01020304).putLong(-3).putShort((short) 9).flip();
            System.out.println(ch.write(out) + " " + ch.position() + " " + ch.size());
            ByteBuffer in = ByteBuffer.allocateDirect(16);
            System.out.println(ch.read(in, 4) + " " + ch.position() + " " + ch.read(in));
            in.flip();
            System.out.println(in.getLong() + " " + in.getShort() + " " + in.remaining());
            ch.write(ByteBuffer.wrap(new byte[] {1, 2, 3}), 20);
            System.out.println(ch.size() + " " + ch.position());
            ch.truncate(6);
            System.out.println(ch.size() + " " + ch.position());
            ch.force(true);
            ch.position(5);
            in.clear();
            System.out.println(ch.read(in) + " " + in.get(0));
        }
        Path one = Files.createTempFile(dir, "t", ".tmp"), two = Files.createTempFile(dir, "t", ".tmp");
        System.out.println(one.equals(two) + " " + Files.exists(one) + " " + one.toString().endsWith(".tmp"));
        try (FileChannel ch = FileChannel.open(one, StandardOpenOption.WRITE); FileLock lock = ch.lock()) {
            System.out.println(lock.isValid() + " " + lock.isShared());
            try {
                ch.tryLock();
            } catch (OverlappingFileLockException e) {
                System.out.println("locked already");
            }
        }
        Files.delete(one);
        Files.delete(two);
        System.out.println(System.getenv("no such variable"));
        try (var lines = Files.lines(a)) {
            System.out.println(lines.count());
        }
        try (var walk = Files.walk(dir)) {
            var all = new ArrayList<>(walk.toList());
            Collections.sort(all, Collections.reverseOrder());
            for (Path p : all) {
                System.out.println(p);
                Files.delete(p);
            }
        }
        System.out.println(Files.exists(dir));
    }
}
