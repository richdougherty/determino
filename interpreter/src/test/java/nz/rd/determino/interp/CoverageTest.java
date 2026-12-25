package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import nz.rd.determino.interp.classes.ClassSource;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/**
 * Ordinary Java, stepped from the JDK's own class files: each probe under probe.cov gives on the sequential machine
 * what it gives on the host, in what it returns and in what it prints.
 */
class CoverageTest {
    private static final String NOT_ON_WINDOWS = "the machine steps the JDK of the host, and the Windows JDK asks for natives of its own for files and sockets, which are not modelled yet";

    private static final ClassSource SOURCE = new ClassSource(Path.of("target/test-classes"));

    /** Probes whose outcome and output are the host's. Bsm is a class written by {@link probe.cov.BsmGen}: call sites with the program's own bootstrap methods. */
    private static final List<String> SAME = List.of("Lang", "Text", "Coll", "Refl", "Invoke", "Out", "Threads", "Indy", "Bsm", "More", "InitFail", "Format",
        "Digest", "Annot", "ProxyP", "Virtual", "Props");

    /**
     * Probes known not to run, each with what ends it (asserted below, so a change shows):
     * Selecting - a selector over channels: ends by name at the first native of the JDK's epoll.
     */
    private static final List<String[]> NOT_YET = List.<String[]>of(
        new String[] {"Selecting", "not modelled: waiting for channels with a Selector (native sun/nio/ch/"});

    @BeforeAll
    static void writeTheGeneratedProbe() throws Exception {
        probe.cov.BsmGen.main(new String[] {"target/test-classes"});
    }

    /** What the class returns and what it prints, on this JVM. */
    private static String[] onHost(String className) throws Exception {
        PrintStream out = System.out;
        PrintStream err = System.err;
        ByteArrayOutputStream printed = new ByteArrayOutputStream();
        PrintStream both = new PrintStream(printed, true, StandardCharsets.UTF_8);
        System.setOut(both);
        System.setErr(both);
        try {
            return new String[] {String.valueOf(Class.forName(className).getMethod("run").invoke(null)), printed.toString(StandardCharsets.UTF_8)};
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
    }

    @DisabledOnOs(value = OS.WINDOWS, disabledReason = NOT_ON_WINDOWS)
    @Test
    void ordinaryJavaGivesWhatTheHostGives() throws Exception {
        StringBuilder different = new StringBuilder();
        for (String name : SAME) {
            String[] host = onHost("probe.cov." + name);
            Referee.Run r = new Referee(Platform.sequential(), SOURCE).run("probe.cov." + name, Chooser.FIRST);
            System.out.println(name + ": " + r.steps() + " steps");
            if (!host[0].equals(r.outcome()) || !host[1].equals(r.out())) {
                different.append(name).append("\n  host: ").append(host[0]).append(" printed ").append(host[1]).append("\n  here: ").append(r.outcome()).append(" printed ").append(r.out()).append('\n');
            }
        }
        assertEquals("", different.toString());
    }

    @DisabledOnOs(value = OS.WINDOWS, disabledReason = NOT_ON_WINDOWS)
    @Test
    void whatIsNotModelledEndsAsListed() {
        for (String[] probe : NOT_YET) {
            Referee.Run r = new Referee(Platform.sequential(), SOURCE).run("probe.cov." + probe[0], Chooser.FIRST);
            assertTrue(r.outcome().contains(probe[1]), probe[0] + ": " + r.outcome());
        }
    }

    /**
     * A search with a run that meets what has no model names it. The run is among the outcomes by that name, the
     * search is not one of every schedule, and its words don't say that nothing else was found.
     */
    @Test
    void aSearchNamesWhatIsNotModelledAndClaimsNoMore() {
        for (Platform p : new Platform[] {Platform.sequential(), Platform.hotspot(Platform.Arch.X86_64, Platform.Tier.C2)}) {
            for (boolean byStates : new boolean[] {false, true}) {
                Referee referee = new Referee(p, SOURCE);
                referee.states = byStates;
                Referee.Search s = referee.search("probe.cov.Selecting", 1000);
                assertTrue(s.notModelled() != null && s.notModelled().startsWith("waiting for channels with a Selector"), p + ": " + s.notModelled());
                assertTrue(!s.exhaustive(), "it has not tried every schedule: what lies behind is not known");
                assertEquals(java.util.Set.of("not modelled: " + s.notModelled()), s.outcomes().keySet());
                assertTrue(s.toString().contains("no model of: waiting for channels") && !s.toString().contains("every schedule"), s.toString());
            }
        }
    }
}
