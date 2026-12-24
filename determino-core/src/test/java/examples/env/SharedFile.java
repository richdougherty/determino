package examples.env;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Two threads at one open file: each read and each write takes the position and moves it at once. */
public final class SharedFile {
    private SharedFile() {}

    private interface Io {
        void run() throws Exception;
    }

    private static Path file(String holds) throws Exception {
        return Files.writeString(Files.createTempDirectory("shared").resolve("f"), holds);
    }

    private static void both(Io a, Io b) throws Exception {
        Thread t = new Thread(() -> {
            try {
                a.run();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        t.start();
        b.run();
        t.join();
    }

    private static ByteBuffer bytes(String s) {
        return ByteBuffer.wrap(s.getBytes());
    }

    public static String stream() throws Exception {
        Path f = file("");
        try (FileOutputStream out = new FileOutputStream(f.toFile())) {
            both(() -> out.write("aa".getBytes()), () -> out.write("bb".getBytes()));
        }
        return Files.readString(f);
    }

    public static String randomAccess() throws Exception {
        Path f = file("");
        try (RandomAccessFile out = new RandomAccessFile(f.toFile(), "rw")) {
            both(() -> out.write("aa".getBytes()), () -> out.write("bb".getBytes()));
        }
        return Files.readString(f);
    }

    /** Gathering writes: each lands whole. */
    public static String channel() throws Exception {
        Path f = file("");
        try (FileChannel out = FileChannel.open(f, StandardOpenOption.WRITE)) {
            both(() -> out.write(new ByteBuffer[] {bytes("a"), bytes("a")}), () -> out.write(bytes("bb")));
        }
        return Files.readString(f);
    }

    /** Two channels that append: each write lands at the end there is then. */
    public static String appending() throws Exception {
        Path f = file("");
        try (FileChannel a = FileChannel.open(f, StandardOpenOption.APPEND);
                FileChannel b = FileChannel.open(f, StandardOpenOption.APPEND)) {
            both(() -> a.write(bytes("aa")), () -> b.write(bytes("bb")));
        }
        return Files.readString(f);
    }

    public static String reading() throws Exception {
        byte[] a = new byte[2];
        byte[] b = new byte[2];
        try (FileInputStream in = new FileInputStream(file("aabb").toFile())) {
            both(() -> in.read(a), () -> in.read(b));
        }
        return new String(a) + new String(b);
    }

    /** A lock needs the channel open for what it guards. */
    public static String locks() throws Exception {
        try (FileChannel out = FileChannel.open(file(""), StandardOpenOption.WRITE)) {
            return "locked " + out.tryLock(0, 1, true);
        } catch (RuntimeException e) {
            return e.getClass().getSimpleName();
        }
    }
}
