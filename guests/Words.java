import java.io.File;
import java.nio.file.*;
import java.util.*;

/** What words a JVM is told that another starts: with blanks, quotes and backslashes, and with stars. */
public class Words {
    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            System.out.print("<" + String.join("><", args) + ">");
            return;
        }
        Path dir = Files.createTempDirectory("words");
        for (String name : new String[] {"b.txt", "A.txt", ".c"}) {
            Files.createFile(dir.resolve(name));
        }
        Files.createFile(Files.createDirectory(dir.resolve("sub")).resolve("in"));
        String path = new File(System.getProperty("java.class.path").split(File.pathSeparator)[0]).getAbsolutePath();
        for (String word : new String[] {"plain", "two words", "", " ", "a\"b", "a \"b\" c", "\"quoted\"", "ends in\\", "ends\\",
                "a\\\\b", "a\\\"b", "tab\there", "%PATH", "*", "?.TXT", "sub/*", "none*", "* *"}) {
            Process p = new ProcessBuilder(ProcessHandle.current().info().command().get(), "-cp", path, "Words", word, "next")
                .directory(dir.toFile()).start();
            System.out.println("<" + word + ">: " + new String(p.getInputStream().readAllBytes()) + " " + p.waitFor());
        }
    }
}
