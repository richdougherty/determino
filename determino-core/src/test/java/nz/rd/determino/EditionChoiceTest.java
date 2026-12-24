package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.scoped.Programs;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import org.junit.jupiter.api.Test;

/**
 * A run with no edition chosen (by a call, by the build's property, or by the schedule it replays) runs under
 * {@link Edition#LATEST} and says so once per JVM on stderr, with the line to pin it. A build that sets
 * {@code -Ddetermino.edition=required} refuses such a run instead.
 */
class EditionChoiceTest {
    /** As a factory makes it where the build names no edition. */
    private static Scenario unchosen() {
        return Scenario.of(Programs.class, "weakCas").edition(Edition.LATEST, false);
    }

    /** What the warning printed while {@code body} ran, with the once-per-JVM flag reset first. */
    private static String stderrOf(Runnable body) {
        java.io.PrintStream was = Sandbox.warningTo;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        Sandbox.WARNED.set(false);
        Sandbox.warningTo = new java.io.PrintStream(out, true);
        try {
            body.run();
        } finally {
            Sandbox.warningTo = was;
        }
        return out.toString();
    }

    @Test
    void aRunWithNoEditionChosenWarnsOnceAndRunsUnderTheLatest() {
        // The build's tests may set a model of their own: the warning names the one in force, so set the default's.
        String err = stderrOf(() -> {
            assertEquals("true true", unchosen().memoryModel(MemoryModel.X86_64).spuriousCasFailures(false).run(Oracle.usual()).label());
            assertEquals("true true", unchosen().memoryModel(MemoryModel.X86_64).spuriousCasFailures(false).run(Oracle.usual()).label());
            unchosen().explore(1, Reduction.NEEDED_DEPARTURES, 10);
        });
        assertEquals(
                "determino: ran under 2026-12-typical (X86_64), the latest; pin it with"
                        + " .edition(Edition.E2026_12_TYPICAL), @DeterminoSettings(edition = \"2026-12-typical\") on a JUnit"
                        + " test's class, or -Ddetermino.edition=2026-12-typical"
                        + System.lineSeparator(),
                err);
        // Describing it, and setting it up further, is not running it.
        assertEquals("", stderrOf(() -> assertTrue(unchosen().describe().endsWith(" 2026-12-typical"))));
    }

    @Test
    void aBuildThatRequiresAChoiceRefusesARunWithNoneWithTheLineToAdd() {
        String was = System.getProperty(Edition.PROPERTY);
        System.setProperty(Edition.PROPERTY, Edition.REQUIRED);
        try {
            String err = stderrOf(() -> {
                IllegalStateException e = assertThrows(IllegalStateException.class, () -> unchosen().run(Oracle.usual()));
                assertTrue(e.getMessage().startsWith("no edition was chosen for this run"), e.getMessage());
                assertTrue(e.getMessage().contains(".edition(Edition.E2026_12_TYPICAL)"), e.getMessage());
                assertTrue(e.getMessage().contains("-Ddetermino.edition=2026-12-typical"), e.getMessage());
                assertTrue(e.getMessage().contains("@DeterminoSettings(edition = \"2026-12-typical\")"), e.getMessage());
                assertThrows(IllegalStateException.class, () -> unchosen().explore(1, Reduction.NEEDED_DEPARTURES, 10));
                assertThrows(IllegalStateException.class, () -> unchosen().memoryModel(MemoryModel.JMM).hoistedReads().run(Oracle.usual()));
                // A call still is a choice.
                assertEquals("true true", unchosen().edition(Edition.E2026_12_MINIMAL).run(Oracle.usual()).label());
            });
            assertEquals("", err);
        } finally {
            if (was == null) {
                System.clearProperty(Edition.PROPERTY);
            } else {
                System.setProperty(Edition.PROPERTY, was);
            }
        }
    }

    @Test
    void anExplicitChoiceWarnsOfNothingLatestIncluded() {
        String err = stderrOf(() -> {
            assertEquals("true true", unchosen().edition(Edition.LATEST).spuriousCasFailures(false).run(Oracle.usual()).label());
            assertEquals("true true", unchosen().edition(Edition.E2026_12_MINIMAL).run(Oracle.usual()).label());
            assertEquals("true true", Scenario.of(Programs.class, "weakCas").spuriousCasFailures(false).run(Oracle.usual()).label(), "the build's property");
        });
        assertEquals("", err);
    }

    @Test
    void aScheduleThatRecordsItsEditionIsAChoiceAndWarnsOfNothing() {
        Schedule recorded = unchosen().edition(Edition.E2026_12_MINIMAL).run(Oracle.usual()).schedule();
        assertTrue(recorded.text().contains("# edition: 2026-12-minimal"), recorded.text());
        String err = stderrOf(() -> assertEquals("true true", unchosen().replay(Schedule.parse(recorded.text())).label()));
        assertEquals("", err);
    }
}
