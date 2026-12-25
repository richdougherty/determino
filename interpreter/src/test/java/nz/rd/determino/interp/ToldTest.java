package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/** What the machine tells of its threads and of itself is what the JVM this test runs on tells. */
class ToldTest {
    private static void same(String method) throws Exception {
        assertEquals(String.valueOf(probe.life.Told.class.getMethod(method).invoke(null)), run(method));
    }

    private static String run(String method) {
        return new Referee(Platform.sequential(), PlainTest.SOURCE).run("probe.life.Told#" + method, Chooser.FIRST).outcome();
    }

    @Test
    void threadsInEachKindOfWait() throws Exception {
        same("waiting");
    }

    /** Past eight threads started by one, ids came twice: a thread's, and those of the objects it makes. */
    @Test
    void noTwoThreadsHaveOneId() throws Exception {
        same("many");
    }

    @Test
    void aStackTraceLeavesOutWhatAJvmHides() throws Exception {
        same("trace");
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "compared with the host, whose separators and names are Windows'; the run's system is a Linux")
    void systemProperties() throws Exception {
        same("properties");
    }

    @Test
    void theProcessorIsThePlatforms() {
        for (Platform.Arch arch : new Platform.Arch[] {Platform.Arch.X86_64, Platform.Arch.AARCH64}) {
            Referee r = new Referee(Platform.hotspot(arch, Platform.Tier.C1), PlainTest.SOURCE);
            r.arguments = java.util.List.of("os.arch");
            assertEquals(arch == Platform.Arch.X86_64 ? "amd64" : "aarch64", r.run("java.lang.System#getProperty(Ljava/lang/String;)Ljava/lang/String;", Chooser.FIRST).outcome());
        }
    }
}
