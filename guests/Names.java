import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;

/** Names of files that differ only in large letters, or in how an accent is written. */
public class Names {
    interface Act {
        Object go() throws Exception;
    }

    static void says(String what, Act a) {
        String said;
        try {
            said = "" + a.go();
        } catch (Exception e) {
            said = e.getClass().getSimpleName();
        }
        System.out.println(what + ": " + shown(said));
    }

    static String shown(String s) {
        StringBuilder all = new StringBuilder();
        s.chars().forEach(c -> all.append(c < 128 ? "" + (char) c : String.format("{%x}", c)));
        return all.toString();
    }

    public static void main(String[] args) throws Exception {
        Path d = Files.createDirectory(Path.of("/tmp/names"));
        String one = "\u00e9t\u00e9", two = "e\u0301te\u0301";
        Files.writeString(d.resolve("Abc"), "1");
        says("another case", () -> Files.readString(d.resolve("aBC")));
        says("made again", () -> Files.createFile(d.resolve("abc")));
        says("its real name", () -> d.resolve("ABC").toRealPath().getFileName());
        says("canonical", () -> new File("/TMP/names/abc").getCanonicalPath());
        says("written over", () -> Files.writeString(d.resolve("abc"), "2").getFileName());
        says("there", () -> Arrays.toString(d.toFile().list()));
        says("a new name for it", () -> new File("/tmp/names/Abc").renameTo(new File("/tmp/names/abc")));
        says("there", () -> Arrays.toString(d.toFile().list()));
        Files.writeString(d.resolve(two), "3");
        says("the accent apart", () -> Files.exists(d.resolve(one)));
        says("listed", () -> Files.list(d).map(p -> p.getFileName().toString()).sorted().toList());
        says("a file's list", () -> Arrays.stream(d.toFile().list()).sorted().toList());
        says("large", () -> Files.exists(d.resolve("\u00c9T\u00c9")));
        says("without", () -> Files.exists(d.resolve("ete")));
        // JDK 21 copies no more of a time than its microseconds.
        Files.setLastModifiedTime(d.resolve("abc"), FileTime.fromMillis(1_000_000_000_123L));
        says("copied", () -> Files.copy(d.resolve("abc"), d.resolve("copy"), StandardCopyOption.COPY_ATTRIBUTES));
        says("its bytes and time", () -> Files.readString(d.resolve("copy")) + " "
                + Files.getLastModifiedTime(d.resolve("copy")).equals(Files.getLastModifiedTime(d.resolve("abc"))));
        says("copied onto", () -> Files.copy(d.resolve("abc"), d.resolve("COPY")));
        says("long", () -> Files.exists(Files.createFile(d.resolve("\u00e9".repeat(200)))));
        says("deleted", () -> Files.deleteIfExists(d.resolve("ABC")) + " " + Files.exists(d.resolve("abc")));
        says("store", () -> Files.getFileStore(d).type());
    }
}
