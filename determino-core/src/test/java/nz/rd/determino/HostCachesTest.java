package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * What the JDK's code outside a run keeps or reads for the whole JVM, where a program can see it
 * ({@link examples.env.HostCaches}): each answers as the run's world says, not the host's.
 */
class HostCachesTest {
    private static String run(String method) {
        Outcome o = Scenario.of(examples.env.HostCaches.class, method).run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        return o.label();
    }

    @Test
    void aCachedBundleExpiresByTheRunsClock() {
        // Was "reloaded false, asked 0": the cache timed the bundle by the host's clock, which hadn't moved.
        assertEquals("reloaded true, asked 1", run("bundleTimeToLive"));
    }

    @Test
    void aCurrencysCutoverGoesByTheRunsClock() {
        // Bulgaria's lev gives way to the euro on 2026-01-01; the run's clock starts in 2000. Was EUR, by the host's.
        String run = run("currencies");
        assertTrue(run.contains("BG=BGN"), run);
        assertFalse(examples.env.HostCaches.currencies().contains("BG=BGN"), "the host is past the cutover");
    }

    @Test
    void theRunsPropertiesAreWhatTheJdksCodeSees() {
        Outcome o = Scenario.of(examples.env.HostCaches.class, "properties")
                .property("line.separator", "\r\n")
                .property("user.dir", "/work")
                .property("java.io.tmpdir", "/scratch")
                .run(Oracle.usual());
        // Was "\n" everywhere but the property itself: the JDK's code took the host's, and System.lineSeparator()
        // always "\n".
        assertEquals("lineSeparator=\\r\\n | format=\\r\\n | println=\\r\\n | newLine=\\r\\n | property=\\r\\n"
                        + " | file.separator=/ | pathSeparator=: | charset=UTF-8 | tmpdir=/scratch | user.dir=/work"
                        + " | absolute=/work/x | path=/work/x | user.home=/home/guest",
                o.label());
        // Unset, a Linux machine's.
        assertTrue(run("properties").startsWith("lineSeparator=\\n | format=\\n | println=\\n | newLine=\\n"));
        // The host's own code, after: its own.
        assertEquals(System.lineSeparator(), String.format("%n"));
    }

    @Test
    void aSystemLoggerIsTheRunsOwn() {
        // Not a leak (a probe of the escape detector's list): System.getLogger goes to the run's java.util.logging,
        // whose levels the next run and the host don't see.
        assertEquals("debug before false, after true", run("systemLogger"));
        assertEquals("debug before false, after true", run("systemLogger"));
        assertFalse(System.getLogger("probe").isLoggable(System.Logger.Level.DEBUG));
    }
}
