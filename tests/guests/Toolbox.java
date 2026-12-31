import java.nio.file.Files;
import java.nio.file.Path;

/** The JDK's own tools as processes: a class put into a jar, listed, shown, and run from there. */
public class Toolbox {
    static void run(String... words) throws Exception {
        String tool = words[0];
        words[0] = System.getProperty("java.home") + "/bin/" + tool;
        Process p = new ProcessBuilder(words).redirectErrorStream(true).start();
        p.getOutputStream().close();
        String said = new String(p.getInputStream().readAllBytes());
        System.out.println(tool + " " + p.waitFor() + ": " + said.lines().toList());
    }

    public static void main(String[] a) throws Exception {
        if (a.length > 0) {
            System.out.println("from the jar: " + a[0]);
            return;
        }
        Path d = Files.createTempDirectory("toolbox");
        try (var in = Toolbox.class.getResourceAsStream("Toolbox.class")) {
            Files.copy(in, d.resolve("Toolbox.class"));
        }
        String jar = d + "/tools.jar";
        run("jar", "--create", "--file", jar, "--main-class", "Toolbox", "-C", d.toString(), "Toolbox.class");
        run("jar", "tf", jar);
        run("java", "-jar", jar, "one");
        run("javap", "-cp", jar, "Toolbox");
    }
}
