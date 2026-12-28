import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;

/** The files under /dev that every program may use. */
public class Devices {
    interface Does {
        Object get() throws Exception;
    }

    static void tell(String what, Does d) {
        Object o;
        try {
            o = d.get();
        } catch (Exception e) {
            o = e;
        }
        System.out.println(what + ": " + o);
    }

    public static void main(String[] args) throws Exception {
        for (String name : new String[] {"null", "zero", "full", "random", "urandom"}) {
            File file = new File("/dev", name);
            Path path = file.toPath();
            System.out.println(file);
            tell("what", () -> {
                BasicFileAttributes a = Files.readAttributes(path, BasicFileAttributes.class);
                return file.exists() + " " + file.isFile() + " " + a.isOther() + " " + a.size() + " " + file.length();
            });
            tell("reads", () -> {
                try (FileInputStream in = new FileInputStream(file)) {
                    byte[] b = new byte[16];
                    Arrays.fill(b, (byte) 1);
                    int available = in.available(), n = in.read(b);
                    boolean noughts = Arrays.equals(b, new byte[16]);
                    return available + " " + n + (noughts ? " noughts" : "") + " " + in.getChannel().position();
                }
            });
            tell("writes", () -> {
                try (FileOutputStream out = new FileOutputStream(file)) {
                    out.write(new byte[100]);
                    return "done";
                }
            });
            tell("a channel", () -> {
                try (FileChannel c = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
                    int read = c.read(ByteBuffer.allocate(8), 100);
                    return read + " " + c.position(50).position() + " " + c.size();
                }
            });
            tell("sync", () -> {
                try (RandomAccessFile f = new RandomAccessFile(file, "rw")) {
                    f.getFD().sync();
                    return "done";
                }
            });
            tell("made again", () -> Files.createFile(path));
        }
        tell("whole", () -> Files.readAllBytes(Path.of("/dev/null")).length);
        tell("below", () -> Files.exists(Path.of("/dev/null/x")) + " " + Files.isDirectory(Path.of("/dev")));
        tell("another way", () -> Path.of("/tmp/../dev/./null").toRealPath());
        try (FileInputStream a = new FileInputStream("/dev/urandom"); FileInputStream b = new FileInputStream("/dev/random")) {
            System.out.println(Arrays.equals(a.readNBytes(16), b.readNBytes(16)));
        } catch (IOException e) {
            System.out.println(e);
        }
    }
}
