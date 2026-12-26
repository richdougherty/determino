import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import static java.nio.file.StandardOpenOption.APPEND;
import static java.nio.file.StandardOpenOption.WRITE;

/** Two who append to one file, by turns: each goes on behind the other. */
public class Appends {
    static ByteBuffer of(String s) { return ByteBuffer.wrap(s.getBytes()); }

    public static void main(String[] args) throws Exception {
        Path f = Files.createTempFile("appends", null);
        try (var a = FileChannel.open(f, WRITE, APPEND); var b = FileChannel.open(f, WRITE, APPEND)) {
            a.write(of("one"));
            b.write(of("two"));
            a.write(new ByteBuffer[] {of("thr"), of("ee")});
            System.out.println(a.position() + " " + b.position());
            b.write(of("4"));
        }
        System.out.println(Files.readString(f));
        try (var a = new FileOutputStream(f.toFile(), true); var b = new FileOutputStream(f.toFile(), true)) {
            a.write(of("five").array());
            b.write(of("six").array());
        }
        System.out.println(Files.readString(f));
        Files.delete(f);
    }
}
