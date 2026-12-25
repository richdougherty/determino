import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Runs every program in probes/, or those named, each in a JVM of its own, and writes what they printed to out/. */
public class Run {
    private static final Path OUT = Path.of("out");
    private static final Pattern FIRST_LINE = Pattern.compile("// flags:([^;]*); seconds: *(\\d+)");
    private static final Path BIN = Path.of(System.getProperty("java.home"), "bin");

    public static void main(String[] args) throws Exception {
        Files.createDirectories(OUT);
        String summary = "";
        run("machine", 60, machine());
        run("flags", 60, List.of(BIN.resolve("java").toString(), "-XX:+PrintFlagsFinal", "-version"));
        List<Path> probes;
        try (var all = Files.list(Path.of("probes"))) {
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
                throw new IllegalArgumentException(p + ": its first line isn't \"// flags: ...; seconds: N\"");
            }
            String how = run(name, 60, List.of(BIN.resolve("javac").toString(), "-d", classes.toString(), p.toString()));
            if (how.startsWith("exit 0")) {
                List<String> java = new ArrayList<>(List.of(BIN.resolve("java").toString()));
                String flags = first.group(1).trim();
                if (!flags.isEmpty()) {
                    java.addAll(List.of(flags.split(" +")));
                }
                java.addAll(List.of("-cp", classes.toString(), name));
                how = run(name, Integer.parseInt(first.group(2)), java);
            } else {
                how = "not compiled: " + how;
            }
            summary += name + ": " + how + "\n";
        }
        Files.writeString(OUT.resolve("summary.txt"), summary);
        System.out.print(summary);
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
