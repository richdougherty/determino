import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs every program in the folders of probes/, or those named, each in a JVM of its own, and writes what they printed to out/.
 * A program's first line says how: the JVM's flags, a time limit and, where it takes arguments, one run for each set of them.
 */
public class Run {
    private static final Path OUT = Path.of("out");
    private static final Pattern FIRST_LINE = Pattern.compile("// flags:([^;]*); seconds: *(\\d+)(?:; arguments:(.*))?");
    private static final Path BIN = Path.of(System.getProperty("java.home"), "bin");

    public static void main(String[] args) throws Exception {
        Files.createDirectories(OUT);
        String summary = "";
        run("machine", 60, machine());
        run("flags", 60, List.of(BIN.resolve("java").toString(), "-XX:+PrintFlagsFinal", "-version"));
        List<Path> probes;
        try (var all = Files.walk(Path.of("probes"))) {
            probes = all.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
        Path classes = Files.createTempDirectory("probes");
        for (Path p : probes) {
            String name = p.getFileName().toString().replace(".java", "");
            if (args.length > 0 && !List.of(args).contains(name)) {
                continue;
            }
            Matcher first = FIRST_LINE.matcher(Files.readAllLines(p).get(0));
            if (!first.matches()) {
                throw new IllegalArgumentException(p + ": its first line isn't \"// flags: ...; seconds: N\", perhaps with \"; arguments: ... | ...\"");
            }
            String how = run(name, 60, List.of(BIN.resolve("javac").toString(), "-d", classes.toString(), p.toString()));
            if (!how.startsWith("exit 0")) {
                summary += name + ": not compiled: " + how + "\n";
                continue;
            }
            String[] sets = first.group(3) == null ? new String[] {""} : first.group(3).split("\\|");
            for (int i = 0; i < sets.length; i++) {
                List<String> java = new ArrayList<>(List.of(BIN.resolve("java").toString()));
                java.addAll(words(first.group(1)));
                java.addAll(List.of("-cp", classes.toString(), name));
                java.addAll(words(sets[i]));
                String run = sets.length == 1 ? name : name + "-" + (i + 1);
                summary += run + (sets[i].isBlank() ? "" : " (" + sets[i].trim() + ")") + ": " + run(run, Integer.parseInt(first.group(2)), java) + "\n";
            }
        }
        Files.writeString(OUT.resolve("summary.txt"), summary);
        System.out.print(summary);
    }

    private static List<String> words(String line) {
        return line.isBlank() ? List.of() : List.of(line.trim().split(" +"));
    }

    /** What the system says of itself, each in its own way. */
    private static List<String> machine() {
        String os = System.getProperty("os.name");
        if (os.startsWith("Windows")) {
            return List.of("powershell", "-NoProfile", "-Command",
                    "Get-CimInstance Win32_Processor | Format-List Name,NumberOfCores,NumberOfLogicalProcessors; "
                            + "Get-CimInstance Win32_OperatingSystem | Format-List Caption,Version,TotalVisibleMemorySize");
        }
        return List.of("sh", "-c", os.startsWith("Mac")
                ? "sw_vers; uname -a; sysctl machdep.cpu.brand_string hw.ncpu hw.memsize"
                : "uname -a; lscpu; free -m; head -3 /etc/os-release");
    }

    /** Runs it and says how it ended; what it printed goes to a file, so that one which hangs is ended in time. */
    private static String run(String name, int seconds, List<String> command) throws Exception {
        File to = OUT.resolve(name + ".txt").toFile();
        long start = System.nanoTime();
        ProcessBuilder b = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(to);
        if (!System.getProperty("os.name").startsWith("Windows")) {
            b.environment().put("LC_ALL", System.getProperty("os.name").startsWith("Mac") ? "en_US.UTF-8" : "C.UTF-8"); // Or file names are ASCII.
        }
        Process p = b.start();
        boolean ended = p.waitFor(seconds, TimeUnit.SECONDS);
        long ms = (System.nanoTime() - start) / 1_000_000;
        p.destroyForcibly().waitFor();
        return (ended ? "exit " + p.exitValue() : "ended after its limit of " + seconds + " s") + ", " + ms + " ms";
    }
}
