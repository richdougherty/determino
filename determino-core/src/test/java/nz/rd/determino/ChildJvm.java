package nz.rd.determino;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * A JVM that a test starts, for what only a new one shows. It has five minutes, far more than any needs on a busy machine,
 * and one that takes longer fails the test with what it said, determino's log included, and where its threads are.
 */
public final class ChildJvm {
    private ChildJvm() {}

    /** What the JVM printed, its log's lines too ({@link #isLog}), once it has ended with status 0. */
    public static String output(ProcessBuilder command) throws IOException, InterruptedException {
        return output(command, 300);
    }

    static String output(ProcessBuilder command, int seconds) throws IOException, InterruptedException {
        command.environment().putIfAbsent("DETERMINO_LOG", "true");
        // To a file: a read of a pipe would wait for a JVM that hangs, for good.
        Path out = Files.createTempFile("child-jvm", ".txt"), threads = Files.createTempFile("child-jvm", ".txt");
        try {
            Process p = command.redirectErrorStream(true).redirectOutput(out.toFile()).start();
            boolean ended = p.waitFor(seconds, TimeUnit.SECONDS);
            if (!ended) {
                Process stacks = new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "jstack").toString(), "" + p.pid())
                        .redirectErrorStream(true)
                        .redirectOutput(threads.toFile())
                        .start();
                stacks.waitFor(1, TimeUnit.MINUTES);
                stacks.destroyForcibly().waitFor();
                p.destroyForcibly().waitFor();
                throw new AssertionError("not ended after " + seconds + " seconds. It said:\n" + Files.readString(out)
                        + "\nIts threads:\n" + Files.readString(threads));
            }
            String said = Files.readString(out);
            if (p.exitValue() != 0) {
                throw new AssertionError("ended with status " + p.exitValue() + ". It said:\n" + said);
            }
            return said;
        } finally {
            Files.deleteIfExists(out);
            Files.deleteIfExists(threads);
        }
    }

    /** Whether the line is of determino's log, not one of its notices ("determino: ..."). */
    public static boolean isLog(String line) {
        return line.startsWith("determino ") && line.indexOf("s  ") > 0;
    }
}
