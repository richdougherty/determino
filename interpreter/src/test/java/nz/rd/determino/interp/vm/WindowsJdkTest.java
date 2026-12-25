package nz.rd.determino.interp.vm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import nz.rd.determino.interp.Platform;
import nz.rd.determino.interp.Referee;
import nz.rd.determino.interp.classes.ClassSource;
import nz.rd.determino.interp.os.Os;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Test;

/** What the classes of a Windows JDK are given, which are stepped where the tests run on Windows: here only the values, which any system can check. */
class WindowsJdkTest {
    @Test
    void theEnvironmentIsOneTextWithZerosInIt() {
        assertEquals("HOME=/home/run\0LANG=C.UTF-8\0PATH=/usr/bin:/bin\0USER=run\0\0", OsNatives.environmentBlock(Os.of(Platform.Os.LINUX).environment()));
        assertEquals("\0", OsNatives.environmentBlock(Map.of()));
    }

    /** Read as ProcessEnvironment reads it: up to each zero, the first "=" after a name's first letter parting name and value. */
    @Test
    void theEnvironmentReadAgainIsTheSame() {
        Map<String, String> environment = Map.of("A", "", "B", "x=y", "=C:", "C:\\run", "Path", "C:\\Windows");
        Map<String, String> read = new HashMap<>();
        for (String one : OsNatives.environmentBlock(environment).split("\0")) {
            int equals = one.indexOf('=', 1);
            read.put(one.substring(0, equals), one.substring(equals + 1));
        }
        assertEquals(environment, read);
    }

    @Test
    void aWorkingDirectoryHasADrive() {
        assertEquals("C:\\run", OsNatives.windowsDirectory("/run"));
        assertEquals("C:\\a\\b", OsNatives.windowsDirectory("/a/b"));
        assertEquals("C:\\run", OsNatives.windowsDirectory("C:\\run"));
    }

    /** On either JDK: a relative path is under the working directory, and the environment is the run's. */
    @Test
    void pathsAndTheEnvironment() {
        String seen = new Referee(Platform.sequential(), new ClassSource(Path.of("target/test-classes"))).run("probe.life.Where#paths", Chooser.FIRST).outcome();
        assertEquals("true a b /run / run 4", seen);
    }
}
