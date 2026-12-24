package nz.rd.determino.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The agent jar as built (determino-repro-*-agent.jar) on a plain JVM whose class path holds only the program: it
 * forces a lost update in {@link examples.race.Counter}.
 */
class RaceAgentIT {
    private static final String RACE = """
            race lost-update
            A read  examples.race.Counter.count
            B read  examples.race.Counter.count
            A write examples.race.Counter.count
            B write examples.race.Counter.count
            """;

    @Test
    void theAgentJarForcesTheRaceOnAPlainJvm(@TempDir Path tmp) throws Exception {
        Path agent = Path.of(System.getProperty("determino.raceAgent", "target/determino-repro-agent.jar"));
        assertTrue(Files.isRegularFile(agent), "no agent jar at " + agent);
        Path file = Files.writeString(tmp.resolve("lost-update.race"), RACE);
        String program = Path.of(examples.race.Counter.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        for (int round = 0; round < 3; round++) {
            Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-javaagent:" + agent + "=" + file, "-cp", program, "examples.race.Counter").start();
            String out = new String(p.getInputStream().readAllBytes()).trim();
            String err = new String(p.getErrorStream().readAllBytes());
            assertEquals(0, p.waitFor(), err);
            assertTrue(err.contains("[race] every event happened"), err);
            String count = out.lines().reduce((a, b) -> b).orElseThrow();
            assertTrue(Integer.parseInt(count) < 200, "no update was lost: " + count);
        }
    }
}
