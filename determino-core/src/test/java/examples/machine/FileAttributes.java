package examples.machine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.Set;
import java.util.stream.Collectors;

/** The disk's attributes as a program reads them: the owner, the modes, the store. The same in every run. */
public class FileAttributes {
    static String attempt(String what, Attempt a) {
        try {
            return what + " -> " + a.run();
        } catch (Throwable t) {
            return what + " -> " + t;
        }
    }

    interface Attempt { Object run() throws Exception; }

    static String modes(Set<PosixFilePermission> p) {
        return p.stream().map(Enum::name).sorted().collect(Collectors.joining(","));
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("set")) {
            // The setters: the disk keeps no modes, owners or groups, so the run says so.
            Path f = Path.of("/work/f.txt");
            Files.createDirectories(f.getParent());
            Files.writeString(f, "hello");
            Files.getFileAttributeView(f, PosixFileAttributeView.class).setOwner((UserPrincipal) () -> "root");
            return;
        }
        Path dir = Path.of("/work/attrs");
        Files.createDirectories(dir);
        Path f = Files.writeString(dir.resolve("f.txt"), "hello");
        System.out.println(attempt("owner", () -> Files.getOwner(f).getName()));
        System.out.println(attempt("dir modes", () -> modes(Files.getPosixFilePermissions(dir))));
        System.out.println(attempt("file modes", () -> modes(Files.getPosixFilePermissions(f))));
        System.out.println(attempt("attributes", () -> {
            PosixFileAttributes a = Files.readAttributes(f, PosixFileAttributes.class);
            return a.owner().getName() + " " + a.group().getName() + " " + a.isRegularFile() + " " + a.size();
        }));
        System.out.println(attempt("basic", () -> Files.readAttributes(f, java.nio.file.attribute.BasicFileAttributes.class).size()));
        System.out.println(attempt("view", () -> {
            PosixFileAttributeView v = Files.getFileAttributeView(f, PosixFileAttributeView.class);
            return v.name() + " " + v.getOwner().getName() + " " + v.readAttributes().owner().getName();
        }));
        System.out.println(attempt("posix view", () -> Files.getFileAttributeView(f, PosixFileAttributeView.class).readAttributes().permissions().size()));
        System.out.println(attempt("basic view", () -> Files.getFileAttributeView(f, BasicFileAttributeView.class).readAttributes().size()));
        System.out.println(attempt("acl view", () -> Files.getFileAttributeView(f, java.nio.file.attribute.AclFileAttributeView.class)));
        System.out.println(attempt("missing", () -> Files.getOwner(dir.resolve("none"))));
        System.out.println(attempt("store", () -> {
            java.nio.file.FileStore s = Files.getFileStore(f);
            return s.name() + " " + s.type() + " " + s.getTotalSpace() + " " + s.getUsableSpace() + " " + s.isReadOnly() + " "
                    + s.supportsFileAttributeView("posix") + " " + s.supportsFileAttributeView(java.nio.file.attribute.AclFileAttributeView.class);
        }));
    }
}
