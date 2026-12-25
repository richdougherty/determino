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

/**
 * Ordinary Java, stepped from the JDK's own class files: each probe under probe.cov gives on the sequential machine
 * what it gives on the host, in what it returns and in what it prints.
 */
class CoverageTest {
    private static final ClassSource SOURCE = new ClassSource(Path.of("target/test-classes"));

    /** Probes whose outcome and output are the host's. Bsm is a class written by {@link probe.cov.BsmGen}: call sites with the program's own bootstrap methods. */
    private static final List<String> SAME = List.of("Lang", "Text", "Coll", "Refl", "Invoke", "Out", "Threads", "Indy", "Bsm", "More", "InitFail", "Format");

    /**
     * Probes known not to run, each with what ends it (asserted below, so a change shows):
     * Digest - a message digest needs the security providers, whose set-up reads the java.security file of a JDK
     *     installation; the JDK's own code throws InternalError("Error loading java.security file").
     * Annot - reading an annotation by reflection: ends by name at the native Class.getConstantPool (members are made
     *     without their annotation bytes).
     * ProxyP - java.lang.reflect.Proxy: ends by name (a class defined while the program runs, in a module and a loader).
     * Virtual - a virtual thread: ends by name at the native ContinuationSupport.isSupported0.
     */
    private static final List<String[]> NOT_YET = List.of(
        new String[] {"Digest", "InternalError"},
        new String[] {"Annot", "not modelled: native java/lang/Class.getConstantPool"},
        new String[] {"ProxyP", "not modelled: dynamic proxies"},
        new String[] {"Virtual", "not modelled: native jdk/internal/vm/ContinuationSupport.isSupported0"});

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

    @Test
    void whatIsNotModelledEndsAsListed() {
        for (String[] probe : NOT_YET) {
            Referee.Run r = new Referee(Platform.sequential(), SOURCE).run("probe.cov." + probe[0], Chooser.FIRST);
            assertTrue(r.outcome().contains(probe[1]), probe[0] + ": " + r.outcome());
        }
    }
}
