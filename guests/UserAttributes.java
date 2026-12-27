import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.UserDefinedFileAttributeView;
import java.util.TreeMap;
import java.util.TreeSet;

/** What a program keeps beside a file's contents, in the directory that it is given. */
public class UserAttributes {
    static Path dir;

    interface Does {
        Object it() throws Exception;
    }

    static void says(String what, Does does) {
        String said;
        try {
            said = String.valueOf(does.it());
        } catch (Exception e) {
            said = e.toString().replace(dir + "/", "");
        }
        System.out.println(what + ": " + said);
    }

    static UserDefinedFileAttributeView of(Path p, LinkOption... how) {
        return Files.getFileAttributeView(p, UserDefinedFileAttributeView.class, how);
    }

    static ByteBuffer bytes(String s) {
        return ByteBuffer.wrap(s.getBytes());
    }

    static TreeSet<String> names(Path p) throws Exception {
        return new TreeSet<>(of(p).list());
    }

    public static void main(String[] args) throws Exception {
        dir = Path.of(args[0]);
        Path f = dir.resolve("f"), g = dir.resolve("g"), link = dir.resolve("link");
        Files.writeString(f, "x");
        UserDefinedFileAttributeView v = of(f);
        says("can", () -> Files.getFileStore(f).supportsFileAttributeView("user"));
        says("none yet", v::list);
        says("write", () -> v.write("one", bytes("first")));
        says("write a part", () -> {
            ByteBuffer b = ByteBuffer.wrap("abcdef".getBytes(), 2, 3);
            return v.write("two", b) + " " + b;
        });
        says("names", () -> names(f));
        says("size", () -> v.size("one"));
        says("size of none", () -> v.size("none"));
        says("read", () -> {
            ByteBuffer b = ByteBuffer.allocate(20);
            int n = v.read("one", b);
            return n + " " + b + " " + new String(b.array(), 0, n);
        });
        says("read into too little", () -> v.read("one", ByteBuffer.allocate(3)));
        says("read into nothing", () -> v.read("one", ByteBuffer.allocate(0)));
        says("read outside the heap", () -> {
            ByteBuffer b = ByteBuffer.allocateDirect(9);
            return v.read("two", b) + " " + (char) b.get(0);
        });
        says("read none", () -> v.read("none", ByteBuffer.allocate(3)));
        says("write over it", () -> v.write("one", bytes("2")) + " " + v.size("one"));
        says("empty", () -> v.write("empty", bytes("")) + " " + v.size("empty") + " " + v.read("empty", ByteBuffer.allocate(4)));
        says("delete", () -> {
            v.delete("two");
            return names(f);
        });
        says("delete none", () -> {
            v.delete("two");
            return "deleted";
        });
        says("get", () -> new String((byte[]) Files.getAttribute(f, "user:one")));
        says("set", () -> {
            Files.setAttribute(f, "user:three", bytes("3"));
            Files.setAttribute(f, "user:four", "4".getBytes());
            return new TreeMap<>(Files.readAttributes(f, "user:*")).keySet();
        });
        says("copy with them", () -> {
            Files.copy(f, g, StandardCopyOption.COPY_ATTRIBUTES);
            return names(g);
        });
        says("copy without", () -> {
            Files.copy(f, g, StandardCopyOption.REPLACE_EXISTING);
            return names(g);
        });
        says("move", () -> {
            Files.move(f, g, StandardCopyOption.REPLACE_EXISTING);
            return names(g);
        });
        says("of a file that is gone", v::list);
        Files.createSymbolicLink(link, g);
        says("by a link", () -> names(link));
        says("of a link", () -> of(link, LinkOption.NOFOLLOW_LINKS).list());
        says("of a directory", () -> of(dir).write("dir", bytes("d")) + " " + names(dir));
        says("a long name", () -> of(g).write("n".repeat(250), bytes("d")));
        says("one too long", () -> of(g).write("n".repeat(251), bytes("d")));
        says("no name", () -> of(g).write("", bytes("d")));
        for (int n : new int[] {3000, 3900, 65536, 65537}) {
            says(n + " bytes", () -> {
                int k = of(g).write("big", ByteBuffer.allocate(n));
                of(g).delete("big");
                return k;
            });
        }
        says("the file's time", () -> {
            var before = Files.getLastModifiedTime(g);
            Thread.sleep(20);
            of(g).write("late", bytes("l"));
            return before.equals(Files.getLastModifiedTime(g)) ? "stays" : "changes";
        });
        says("of one that may not be written", () -> {
            Files.setPosixFilePermissions(g, java.util.Set.of(java.nio.file.attribute.PosixFilePermission.OWNER_READ));
            return of(g).write("late", bytes("l"));
        });
    }
}
