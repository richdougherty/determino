import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;

/** What the system lets a program do with files of root's and with its own, by their permissions. */
public class Permitted {
    interface Act {
        Object does() throws Exception;
    }

    static void says(String what, Act a) {
        try {
            System.out.println(what + ": " + a.does());
        } catch (Exception e) {
            System.out.println(what + ": " + e);
        }
    }

    static Set<PosixFilePermission> may(String s) {
        return PosixFilePermissions.fromString(s);
    }

    public static void main(String[] args) throws Exception {
        Path theirs = Path.of("/etc/resolv.conf"), at = Path.of("/permitted");
        System.out.println(System.getProperty("user.name").equals("root"));
        says("owner", () -> Files.getOwner(theirs));
        says("reads root's", () -> Files.size(theirs) > 0 && Files.readAllBytes(theirs).length > 0);
        says("asks", () ->
                Files.isReadable(theirs) + " " + Files.isWritable(theirs) + " " + Files.isExecutable(theirs));
        says("asks as a File", () ->
                theirs.toFile().canRead() + " " + theirs.toFile().canWrite() + " " + theirs.toFile().canExecute());
        says("asks of /", () ->
                Files.isReadable(Path.of("/")) + " " + Files.isWritable(Path.of("/")) + " " + Files.isExecutable(Path.of("/")));
        says("opens to append", () ->
                { Files.newOutputStream(theirs, StandardOpenOption.APPEND).close(); return "done"; });
        says("opens to write with io", () -> { new RandomAccessFile(theirs.toFile(), "rw").close(); return "done"; });
        says("makes a file in /", () -> { Files.createFile(at); return "done"; });
        says("makes it with io", () -> at.toFile().createNewFile());
        says("deletes it", () -> Files.deleteIfExists(at));
        says("makes a directory in /", () -> { Files.createDirectory(at); return "done"; });
        says("deletes that", () -> Files.deleteIfExists(at));
        says("sets the time", () ->
                { Files.setLastModifiedTime(theirs, Files.getLastModifiedTime(theirs)); return "done"; });
        says("sets the mode", () ->
                { Files.setPosixFilePermissions(theirs, Files.getPosixFilePermissions(theirs)); return "done"; });
        says("sets the time of /tmp", () ->
                { Files.setLastModifiedTime(Path.of("/tmp"), Files.getLastModifiedTime(Path.of("/tmp"))); return "done"; });

        Path d = Files.createDirectory(Path.of("/tmp/permitted")), f = Files.writeString(d.resolve("f"), "text");
        for (String mode : List.of("---rwxrwx", "r--------", "-w-------", "--x------", "---------")) {
            Files.setPosixFilePermissions(f, may(mode));
            says(mode, () -> Files.isReadable(f) + " " + Files.isWritable(f) + " " + Files.isExecutable(f));
            says(mode + " reads", () -> Files.readString(f));
            says(mode + " writes", () -> Files.writeString(f, "text") != null);
        }
        Files.setPosixFilePermissions(f, may("rw-r--r--"));
        for (String mode : List.of("r-x------", "-wx------", "rw-------", "---------")) {
            Files.setPosixFilePermissions(d, may(mode));
            says(mode + " lists", () -> d.toFile().list() != null);
            says(mode + " streams", () -> { Files.list(d).close(); return "done"; });
            says(mode + " goes through", () -> Files.readString(f));
            says(mode + " makes", () -> { Files.createFile(d.resolve("new")); return "done"; });
            says(mode + " deletes", () -> Files.deleteIfExists(d.resolve("new")));
        }
        Files.setPosixFilePermissions(d, may("rwxr-xr-x"));
        Path home = Path.of(System.getProperty("user.home"));
        says("home", () ->
                Files.writeString(home.resolve("kept"), "x") != null && Files.deleteIfExists(home.resolve("kept")));
    }
}
