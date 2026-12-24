package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.FileSystems;
import org.junit.jupiter.api.Test;

/**
 * A run's RunPath (its paths on Windows) is judged as the JDK's UnixPath, the path a run has on Linux and macOS, so a
 * call on one takes the same steps on every host ({@code JavaUtilSeamsTest}'s path cases, on Windows).
 */
class RunPathJudgedTest {
    @Test
    void aRunPathIsJudgedAsUnixPath() {
        Class<?> runPath = RunFileSystem.get().getPath("a", "b").getClass();
        assertEquals(RunFileSystem.UNIX_PATH, JdkCallsRt.jdkClass(runPath));
    }

    /** Where the host's default paths are POSIX's (Linux, macOS), the name is the class's own. */
    @Test
    void theNameIsTheJdksOwnClass() {
        Class<?> host = FileSystems.getDefault().getPath("a").getClass();
        if (java.io.File.separatorChar == '/') {
            assertEquals(RunFileSystem.UNIX_PATH, host.getName());
        }
    }
}
