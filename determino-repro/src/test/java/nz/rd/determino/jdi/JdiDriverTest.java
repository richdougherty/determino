package nz.rd.determino.jdi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("reproducer")
class JdiDriverTest {
    static String cp() {
        return System.getProperty("java.class.path");
    }

    @Test
    void holdsAThreadToLoseAnUpdate() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true);
        try (JdiDriver d = new JdiDriver().output(out)) {
            JdiDriver.Probe atWrite = d.probe(JdiTarget.class.getName() + ":9").thread("A").hold();
            JdiDriver.Probe exitB = d.probe(JdiTarget.class.getName() + "#add:exit").thread("B").trace();
            d.launch("t", JdiTarget.class.getName(), java.util.List.of("-cp", cp()));
            JdiDriver.Hit a = d.await(atWrite, Duration.ofSeconds(30));
            assertEquals(0, a.value("seen"));
            assertEquals(1, a.value("arg0"));
            assertEquals("A", a.threadName());
            for (long end = System.currentTimeMillis() + 30_000; exitB.hits() == 0; ) { // B adds 10 meanwhile
                assertTrue(System.currentTimeMillis() < end, "B never returned");
                Thread.sleep(10);
            }
            a.resume(); // A writes 0 + 1 over B's 10
            for (long end = System.currentTimeMillis() + 30_000; !d.targets().get(0).dead(); ) {
                assertTrue(System.currentTimeMillis() < end, "target didn't end");
                Thread.sleep(10);
            }
            Thread.sleep(200); // the output pump
        }
        // The driver prints its lines with the host's line separator: \r\n on Windows.
        String text = bytes.toString().replace("\r\n", "\n");
        assertTrue(text.contains("[t] counter=1\n") && !text.contains("[t] counter=11"), text);
        assertTrue(text.contains("t B nz.rd.determino.jdi.JdiTarget#add"), text);
    }

    /**
     * A launched JVM's event loop that starts late (a loaded machine) still has the probes armed before the target's
     * code runs. Its start used to be resumed twice: once by the launch and again by the loop's resume of the start
     * event set, which, coming late, also resumed the main thread the class-prepare event had stopped, before its
     * breakpoints were set ("no hit ... trace 0 entries", seen twice in quick suites on 2026-12-21).
     */
    @Test
    void probesAreArmedBeforeTheTargetRunsWhenTheEventLoopStartsLate() throws Exception {
        try (JdiDriver d = new JdiDriver().output(new PrintStream(new ByteArrayOutputStream(), true))
                .eventLoopDelay(Duration.ofMillis(500))) {
            JdiDriver.Probe atWrite = d.probe(JdiTarget.class.getName() + ":9").thread("A").hold();
            d.launch("t", JdiTarget.class.getName(), java.util.List.of("-cp", cp()));
            JdiDriver.Hit a = d.await(atWrite, Duration.ofSeconds(20));
            assertEquals("A", a.threadName());
            a.resume();
        }
    }

    @Test
    void optionsGivenAsAListKeepTheirSpacesAndQuotes() throws Exception {
        for (String value : new String[] {"two words", "say \"hi\" and 'bye'"}) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (JdiDriver d = new JdiDriver().output(new PrintStream(bytes, true))) {
                d.launch("p", JdiProperty.class.getName(), java.util.List.of("-cp", cp(), "-Dmessage=" + value));
                for (long end = System.currentTimeMillis() + 30_000; !d.targets().get(0).dead(); ) {
                    assertTrue(System.currentTimeMillis() < end, "target didn't end");
                    Thread.sleep(10);
                }
                Thread.sleep(200); // the output pump
            }
            String text = bytes.toString().replace("\r\n", "\n"); // the host's line separator
            assertTrue(text.contains("[p] message=" + value + "\n"), text);
        }
    }

    /** On Windows an option's quotes are escaped as the new JVM's C runtime reads them back. */
    @Test
    void anOptionIsEscapedForAWindowsCommandLine() {
        assertEquals("two words", JdiDriver.windowsArgument("two words"));
        assertEquals("say \\\"hi\\\" and 'bye'", JdiDriver.windowsArgument("say \"hi\" and 'bye'"));
        assertEquals("C:\\dir\\x", JdiDriver.windowsArgument("C:\\dir\\x")); // a backslash alone is itself
        assertEquals("a\\\\\\\"b", JdiDriver.windowsArgument("a\\\"b")); // before a quote: doubled, then \"
    }

    @Test
    void predicateAndNth() throws Exception {
        try (JdiDriver d = new JdiDriver().output(null)) {
            // the second call of add whose argument is 10 or more: there's only one, so nth(1) on the filtered hits
            JdiDriver.Probe p = d.probe(JdiTarget.class.getName() + "#add:exit").when(h -> (Integer) h.value("arg0") >= 10).nth(1).hold();
            d.launch("t", JdiTarget.class.getName(), java.util.List.of("-cp", cp()));
            JdiDriver.Hit h = d.await(p, Duration.ofSeconds(30));
            assertEquals("B", h.threadName());
            assertEquals(11, h.value("ret")); // A ran first and alone
            h.resume();
        }
    }

    private static void awaitEnd(JdiDriver.Target t) throws InterruptedException {
        for (long end = System.currentTimeMillis() + 30_000; !t.dead(); ) {
            assertTrue(System.currentTimeMillis() < end, "target didn't end");
            Thread.sleep(10);
        }
    }

    /** It ended the event loop, with the thread stopped for good: every later wait timed out, for no reason given. */
    @Test
    void anAssertionThatFailsInAnActionOrPredicateIsRecordedAndTheThreadRunsOn() throws Exception {
        try (JdiDriver d = new JdiDriver().output(null)) {
            d.probe(JdiTarget.class.getName() + "#add").thread("A").then(h -> {
                throw new AssertionError("not so");
            });
            d.probe(JdiTarget.class.getName() + "#add").thread("B").when(h -> {
                throw new AssertionError("nor so");
            });
            awaitEnd(d.launch("t", JdiTarget.class.getName(), java.util.List.of("-cp", cp())));
            String trace = d.trace().toString();
            assertTrue(trace.contains("action failed: java.lang.AssertionError: not so"), trace);
            assertTrue(trace.contains("predicate failed: java.lang.AssertionError: nor so"), trace);
        }
    }

    /** One JVM that ended (a crashed server of a cluster) doesn't stop a probe being set in the others. */
    @Test
    void aProbeAfterOneJvmEndedIsArmedInTheNext() throws Exception {
        try (JdiDriver d = new JdiDriver().output(null)) {
            awaitEnd(d.launch("dead", JdiTarget.class.getName(), java.util.List.of("-cp", cp())));
            JdiDriver.Probe p = d.probe(JdiTarget.class.getName() + "#add").thread("A").hold();
            d.launch("live", JdiTarget.class.getName(), java.util.List.of("-cp", cp()));
            JdiDriver.Hit h = d.await(p, Duration.ofSeconds(30));
            assertEquals("live", h.target().name());
            h.resume();
        }
    }

    /** In a JVM that runs already, a probe is live as soon as it is armed: it is configured before. */
    @Test
    void aProbeIsConfiguredBeforeItIsArmed() throws Exception {
        try (JdiDriver d = new JdiDriver().output(null)) {
            JdiDriver.Probe first = d.probe(JdiTarget.class.getName() + "#add").thread("A").hold();
            JdiDriver.Target t = d.launch("t", JdiTarget.class.getName(), java.util.List.of("-cp", cp()));
            JdiDriver.Hit a = d.await(first, Duration.ofSeconds(30));
            int[] before = {-1};
            int armed = t.vm().eventRequestManager().breakpointRequests().size();
            d.probe(JdiTarget.class.getName() + ":9", p -> {
                before[0] = t.vm().eventRequestManager().breakpointRequests().size();
                p.thread("B").trace();
            });
            assertEquals(armed, before[0]);
            assertEquals(armed + 1, t.vm().eventRequestManager().breakpointRequests().size());
            a.resume();
        }
    }
}
