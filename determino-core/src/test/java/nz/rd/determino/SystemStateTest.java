package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.env.SystemState;
import java.util.function.UnaryOperator;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * The guest's system properties and environment are the run's own (a Linux JVM's, user {@code guest}; the environment
 * only what the scenario set), guest writes stay in the run, and the line separator is fixed.
 */
class SystemStateTest {
    private static Outcome run(String variant, UnaryOperator<Scenario> extra) {
        return extra.apply(Scenario.of(SystemState.class, "scenario", variant)).run(Oracle.usual());
    }

    private static String out(String variant, UnaryOperator<Scenario> extra) {
        Outcome o = run(variant, extra);
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        return String.join("\n", o.output());
    }

    private static String out(String variant) {
        return out(variant, s -> s);
    }

    @Test
    void unterminatedOutputIsKept() {
        assertEquals("determino.test=null", Scenario.of(SystemState.class, "scenario", "READ").run(Oracle.usual()).label());
    }

    @Test
    void theGuestSeesAJavaLookingPropertiesSet() {
        String r = out("PROPERTIES");
        assertTrue(r.startsWith("java.version="), r);
    }

    @Test
    void guestWritesStayInTheRunAndNeverTouchTheHost() {
        assertEquals("set then read: determino.test=inside", out("WRITE"));
        assertNull(System.getProperty("determino.test"));
    }

    @Test
    void oneRunNeverSeesAnothersProperties() {
        out("WRITE");
        assertEquals("determino.test=null", out("READ"));
    }

    @Test
    void thePropertiesMapIsLive() {
        assertEquals("through the map: determino.map=yes", out("MAP"));
    }

    @Test
    void theEnvironmentIsOnlyWhatTheScenarioSet() {
        assertEquals("env=0 PATH=null set=true", out("ENV"));
        assertEquals("env=2 PATH=/sandbox/bin set=true", out("ENV", s -> s.env("PATH", "/sandbox/bin").env("HOME", "/home/guest")));
    }

    @Test
    void nothingAboutTheHostMachineOrUserLeaksIn() {
        assertEquals("home=/home/guest os=Linux cp=<> sep=true", out("MACHINE"));
    }

    @Test
    void theBoxesPropertyReadersReadTheRunsProperties() {
        assertEquals("42 42 true 3", out("BOXES"));
    }

    @Test
    void setPropertiesNullRestoresWhatTheRunStartedWith() {
        assertEquals("after reset: determino.test=null java.version present given=by the builder",
                out("RESET", s -> s.property("given", "by the builder")));
    }

    @Test
    void theLineSeparatorIsFixedAsALinuxJvm() {
        // Its "\n" ends the first printed line.
        assertEquals("sep=<\n>", out("SEPARATOR"));
    }

    @Test
    void twoRunsSeeTheSameEnvironment() {
        for (long seed : new long[] {0, 7}) {
            Scenario s = Scenario.of(SystemState.class, "scenario", "ENV").env("A", "1");
            assertEquals(s.run(Oracle.random(seed, 0.3)).label(), s.run(Oracle.random(seed, 0.3)).label());
        }
    }
}
