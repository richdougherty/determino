import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.UserDefinedFileAttributeView;
import java.util.Arrays;

/** On Windows: streams of a file beside its contents, as attributes and by `file:name`. In the directory that it is given. */
public class Beside {
    static Path dir;

    interface Does {
        Object it() throws Exception;
    }

    static void says(String what, Does does) {
        String said;
        try {
            said = String.valueOf(does.it());
        } catch (Exception e) {
            said = e.toString().replace(dir + File.separator, "");
        }
        System.out.println(what + ": " + said);
    }

    static UserDefinedFileAttributeView of(Path p) {
        return Files.getFileAttributeView(p, UserDefinedFileAttributeView.class);
    }

    static ByteBuffer bytes(String s) {
        return ByteBuffer.wrap(s.getBytes());
    }

    static String read(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            return new String(in.readAllBytes());
        }
    }

    public static void main(String[] args) throws Exception {
        dir = Path.of(args[0]).toAbsolutePath();
        Path f = dir.resolve("f"), g = dir.resolve("g");
        Files.writeString(f, "contents");
        UserDefinedFileAttributeView v = of(f);
        says("none yet", v::list);
        says("write", () -> v.write("one", bytes("first")) + " " + v.write("Two", bytes("second")));
        says("names", v::list);
        says("size", () -> v.size("ONE"));
        says("read", () -> {
            ByteBuffer b = ByteBuffer.allocate(20);
            return v.read("one", b) + " " + new String(b.array(), 0, b.position());
        });
        says("size of none", () -> v.size("none"));
        says("write over it", () -> v.write("one", bytes("2")) + " " + v.size("one"));
        says("by its path", () -> read(new File(dir + "\\f:one")) + ", " + read(new File(dir + "\\F:two:$DATA")));
        says("the contents", () -> Files.readString(f) + " " + Files.size(f) + " " + read(new File(dir + "\\f::$DATA")));
        says("the directory", () -> Arrays.toString(dir.toFile().list()));
        says("copy", () -> {
            Files.copy(f, g);
            v.write("one", bytes("changed"));
            return of(g).list() + " " + of(g).size("one");
        });
        says("delete", () -> {
            v.delete("two");
            return v.list();
        });
        says("delete none", () -> {
            v.delete("two");
            return "deleted";
        });
        says("delete the file while one is open", () -> {
            try (RandomAccessFile open = new RandomAccessFile(dir + "\\f:one", "r")) {
                Files.delete(f);
                return "deleted";
            }
        });
        says("move", () -> of(Files.move(f, g, StandardCopyOption.REPLACE_EXISTING)).list());
        says("made with a file", () -> {
            try (FileOutputStream out = new FileOutputStream(dir + "\\new:side")) {
                out.write(7);
            }
            File file = new File(dir.toFile(), "new");
            return file.length() + " " + new File(dir + "\\new:side").length() + " " + of(file.toPath()).list();
        });
        says("a new file has none", () -> {
            Files.delete(g);
            Files.writeString(g, "");
            return of(g).list();
        });
        says("of a directory", () -> of(dir).list() + " " + of(dir).write("of all", bytes("d")) + " " + of(dir).list());
        says("no name", () -> of(g).write("", bytes("d")));
        says("two parts", () -> read(new File(dir + "\\f:one:two")));
    }
}
