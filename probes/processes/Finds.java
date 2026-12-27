// flags: ; seconds: 120
import java.io.File;
import java.nio.file.*;
import java.util.*;

/** On Windows: which file CreateProcess takes for a program's name, with and without an extension, a path, blanks, and what it says if there is none. */
public class Finds {
    static Path dir;

    public static void main(String[] args) throws Exception {
        if (!System.getProperty("os.name").startsWith("Windows")) {
            System.out.println("only for Windows");
            return;
        }
        dir = Files.createTempDirectory("finds").toRealPath();
        Path real = Path.of(System.getenv("SystemRoot"), "System32", "hostname.exe");
        for (String copy : new String[] {"only.exe", "both.exe", "my tool.exe", "other.txt", "bare", "two.parts.exe", "sub.exe"}) {
            Files.copy(real, dir.resolve(copy));
        }
        Files.writeString(dir.resolve("both"), "text");
        Files.writeString(dir.resolve("text"), "text");
        Files.writeString(dir.resolve("text.exe"), "text");
        Files.writeString(dir.resolve("empty.exe"), "");
        Files.createDirectory(dir.resolve("sub"));
        Files.createDirectory(dir.resolve("folder"));
        for (String name : new String[] {"only.exe", "only", "ONLY", "only.", "both", "my tool", "my tool.exe", "other.txt", "other", "bare", "bare.", "two.parts", "two.parts.exe",
                "sub", "folder", "text", "text.exe", "empty.exe", "none", "none.exe", "none\\none", "sub\\..\\only"}) {
            starts(new ProcessBuilder(dir + "\\" + name));
        }
        starts(new ProcessBuilder(dir.toString().replace('\\', '/') + "/only.exe"));
        starts(new ProcessBuilder(dir.toString().substring(2) + "\\only"));
        for (String name : new String[] {"hostname", "hostname.exe", "HostName", "only", ".\\only", "only.exe", "java", "", " ", "folder"}) {
            starts(new ProcessBuilder(name));
            starts(new ProcessBuilder(name).directory(dir.toFile()));
        }
        ProcessBuilder path = new ProcessBuilder("only");
        path.environment().put("PATH", dir.toString());
        starts(path);
        for (String line : new String[] {dir + "\\my tool.exe", dir + "\\my tool", "\"" + dir + "\\my tool.exe\" x"}) {
            tells("line " + line, () -> Runtime.getRuntime().exec(line));
        }
        starts(new ProcessBuilder("hostname").directory(dir.resolve("text").toFile()));
        starts(new ProcessBuilder("hostname").directory(new File("")));
        starts(new ProcessBuilder("no-such-program").directory(dir.resolve("none").toFile()));
    }

    interface Start { Process it() throws Exception; }

    static void starts(ProcessBuilder b) {
        tells("<" + b.command().get(0) + ">" + (b.directory() == null ? "" : " in <" + b.directory() + ">"), b::start);
    }

    static void tells(String what, Start start) {
        String said;
        try {
            Process p = start.it();
            p.getInputStream().readAllBytes();
            said = "starts, " + p.waitFor();
        } catch (Exception e) {
            said = e.getCause() == null ? e.toString() : e.getCause().getMessage();
        }
        System.out.println((what + ": " + said).replace(dir.toString(), "DIR").replace(dir.toString().replace('\\', '/'), "DIR").replace(dir.toString().substring(2), "NODRIVE"));
    }
}
