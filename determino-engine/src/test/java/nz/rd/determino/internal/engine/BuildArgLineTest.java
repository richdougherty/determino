package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The build's test JVMs take {@code -DargLine=...} as surefire usually does (a soak test
 * may run with {@code -DargLine=-Xmx3g}), on top of the build's own flags. A surefire argLine of
 * {@code ${surefire.argLine}} alone ignored it in silence. Checked against the root pom: a forked JVM can't tell which
 * flags it wasn't given.
 */
class BuildArgLineTest {
    @Test
    void surefireTakesArgLineAndTheBuildsOwnFlags() throws Exception {
        String root = System.getProperty("determino.root", "..");
        String pom = Files.readString(Path.of(root, "pom.xml"));
        Matcher m = Pattern.compile("<artifactId>maven-surefire-plugin</artifactId>.*?<argLine>([^<]*)</argLine>",
                        Pattern.DOTALL)
                .matcher(pom);
        assertTrue(m.find(), "surefire's argLine in the root pom");
        String argLine = m.group(1);
        assertTrue(argLine.contains("${argLine}") && argLine.contains("${surefire.argLine}"), argLine);
        assertTrue(pom.contains("<argLine></argLine>"), "an empty default, so that ${argLine} is never left as text");
        assertTrue(
                java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments()
                        .contains("-XX:+EnableDynamicAgentLoading"),
                "the build's own flag reached this JVM");
    }
}
