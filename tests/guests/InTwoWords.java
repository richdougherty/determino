import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Options of {@code java} that a process gives another JVM: one whose value is a word of its own, and logs that are off. */
public class InTwoWords {
    static volatile boolean finalized;

    @Override
    @SuppressWarnings("removal")
    protected void finalize() {
        finalized = true;
    }

    static void run(String... options) throws Exception {
        List<String> all = new ArrayList<>(List.of(System.getProperty("java.home") + "/bin/java"));
        all.addAll(List.of(options));
        all.addAll(List.of("-cp", System.getProperty("java.class.path"), "InTwoWords", "child"));
        Path out = Files.createTempFile("out", "");
        Process p = new ProcessBuilder(all).redirectErrorStream(true).redirectOutput(out.toFile()).start();
        System.out.println(String.join(" ", options) + ": " + p.waitFor() + ", " + Files.readString(out).strip());
    }

    @SuppressWarnings("removal")
    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            new InTwoWords();
            for (int i = 0; i < 20 && !finalized; i++) {
                System.gc();
                System.runFinalization();
                Thread.sleep(10);
            }
            System.out.println(finalized ? "finalized" : "not finalized");
            return;
        }
        if (Runtime.version().feature() >= 28) {
            run("--finalization", "disabled");
            run("--finalization", "enabled");
            run("--illegal-final-field-mutation", "deny", "--enable-final-field-mutation", "ALL-UNNAMED");
        }
        run("--finalization=disabled", "-Xlog:disable");
        run("-Xlog:cds=off", "-Xlog:gc*=off,class=off,all=off");
    }
}
