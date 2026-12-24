package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@link EscapesTest}'s baseline holds the classes every system's examples reach: on macOS the default file system's
 * own class ({@code sun.nio.fs.MacOSXFileSystem}), which a Linux JDK doesn't have. Recording it on one system keeps
 * the classes this JDK lacks, and doesn't report them as no longer reached.
 */
class EscapesBaselineTest {
    @Test
    void aClassThisJdkLacksIsAnotherSystems() {
        assertTrue(EscapesTest.otherSystems("sun.nio.fs.NoSuchFileSystem"));
        String other = System.getProperty("os.name").startsWith("Mac") ? "sun.nio.fs.LinuxFileSystem" : "sun.nio.fs.MacOSXFileSystem";
        assertTrue(EscapesTest.otherSystems(other), other);
    }

    @Test
    void aClassThisJdkHasIsNot() {
        assertFalse(EscapesTest.otherSystems("java.io.File"));
        // The host's own default file system's class (UnixFileSystem's subclass on Linux and macOS, Windows' own).
        String own = java.nio.file.FileSystems.getDefault().getClass().getName();
        assertFalse(EscapesTest.otherSystems(own), own);
    }

    /** What only the host's timing reaches stays in the baseline: a run that happens not to reach it must not drop it. */
    @Test
    void theClassesReachedOnlyUnderContentionAreInTheBaseline() throws Exception {
        assertTrue(EscapesTest.baseline().keySet().containsAll(EscapesTest.UNDER_CONTENTION), EscapesTest.UNDER_CONTENTION.toString());
    }
}
