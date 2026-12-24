package nz.rd.determino.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.Scenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** One race file, two readers: the sandbox, and a plain JVM under the agent. */
class RaceFileTest {
    private static final Path FILE = Path.of(System.getProperty("determino.root", ".."), "docs/design/races/lost-update.race");

    @Test
    void theSandboxRunsTheRaceAsWritten() throws Exception {
        Race race = Race.read(FILE);
        assertEquals(race.toString(), Race.parse(race.toString()).toString());
        Scenario counter = Scenario.main(examples.RacyCounter.class);
        Race.Driver d = race.oracle();
        Outcome o = counter.run(d);
        assertTrue(d.finished(), o.label());
        // One update lost at the start; from there the usual run: A's other 99, then B's.
        assertEquals("100", o.label());
    }

    @Test
    void aPlainJvmRunsTheSameFileUnderTheAgent(@TempDir Path tmp) throws Exception {
        Path jar = tmp.resolve("race-agent.jar");
        Manifest mf = new Manifest();
        mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        mf.getMainAttributes().putValue("Premain-Class", RaceAgent.class.getName());
        mf.getMainAttributes().putValue("Class-Path", location(RaceAgent.class) + " " + location(org.objectweb.asm.ClassReader.class) + " "
                + location(org.objectweb.asm.tree.ClassNode.class) + " "
                + location(nz.rd.determino.internal.engine.SystemProperties.class));
        try (OutputStream out = Files.newOutputStream(jar)) {
            new JarOutputStream(out, mf).close();
        }
        String testClasses = Path.of(examples.RacyCounter.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        for (int round = 0; round < 5; round++) {
            Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-javaagent:" + jar + "=" + FILE.toAbsolutePath(),
                    "-cp", testClasses, "examples.RacyCounter").start();
            String out = new String(p.getInputStream().readAllBytes()).trim();
            String err = new String(p.getErrorStream().readAllBytes());
            assertEquals(0, p.waitFor(), err);
            assertTrue(err.contains("[race] every event happened"), err);
            String count = out.lines().reduce((a, b) -> b).orElseThrow();
            assertTrue(Integer.parseInt(count) < 200, "no update was lost: " + count);
        }
    }

    private static String location(Class<?> c) throws Exception {
        return c.getProtectionDomain().getCodeSource().getLocation().toURI().toString();
    }
}
