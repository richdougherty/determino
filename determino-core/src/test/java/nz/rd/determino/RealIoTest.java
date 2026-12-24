package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.io.Escapes;
import examples.jdk.NativeLibraries;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.internal.host.RealIoGuard;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Real I/O through the JDK's own code, stopped in front of the JDK's native methods ({@link RealIo},
 * {@code JdkNatives}): a host's process list stands in. What the sandbox answers itself (the run's resolver and disk,
 * or {@code UNSUPPORTED} at the guest's call) is in {@link #whatWouldReachTheHostIsTheRunsOrRefused}.
 */
class RealIoTest {
    private static Outcome run(RealIo realIo, String method) {
        return Scenario.of(Escapes.class, method).realIo(realIo).run(Oracle.usual());
    }

    private static String failure(RealIo realIo, String method) {
        Outcome o = run(realIo, method);
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.label());
        return o.detail();
    }

    private static String finished(RealIo realIo, String method) {
        Outcome o = run(realIo, method);
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        return o.label();
    }

    @Test
    void aJdkApiThatReachesTheHostsProcessesIsStoppedBeforeTheCall() {
        String why = failure(RealIo.DEFAULT, "processes");
        assertTrue(why.contains("the host's processes"), why);
        assertTrue(why.contains("getProcessPids0"), why);
        assertTrue(why.contains("through java.lang.ProcessHandle.allProcesses"), why);
        assertTrue(why.contains("from examples.io.Escapes.processes("), why);
        assertTrue(why.contains("Stopped before the call"), why);
        assertTrue(why.contains("(reached on thread \"main\")"), why);
    }

    /** A class initialiser of the program's, which determino runs in its turn, was taken for determino's. */
    @Test
    @Tag("reproducer")
    void aClassInitialiserIsTheProgramsToo() {
        String why = failure(RealIo.DEFAULT, "classInitialiser");
        assertTrue(
                why.contains("through java.lang.ProcessHandle.allProcesses, from examples.io.Escapes$Counts("), why);
    }

    /** With no frame of the program's found, the guard let the call be. Now only determino's own that ask for it are let be. */
    @org.junit.jupiter.params.ParameterizedTest
    @Tag("reproducer")
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"methodHandle", "eventHandler", "extendsProxy", "farBelow", "finalizer"})
    void aCallThatNoFrameExplainsIsTheProgramsToo(String program) {
        String why = Scenario.of(examples.io.NobodysFrames.class, program)
                .preciseGc()
                .gc(1)
                .run(Oracle.usual())
                .label();
        assertTrue(why.startsWith("UNSUPPORTED(real I/O (the host's processes)"), why);
        String from =
                switch (program) {
                    case "methodHandle", "eventHandler" -> "no code of the program's that is on the stack"
                            + " (nz.rd.determino.internal.sandbox.Threads called the JDK). ";
                    case "extendsProxy" -> "examples.io.NobodysFrames$Extends.run(";
                    case "farBelow" -> "examples.io.NobodysFrames.farBelow(";
                    default -> "examples.io.NobodysFrames$Finalized.";
                };
        assertTrue(why.contains(", from " + from), why);
        assertTrue(why.contains("Scenario.realIo can allow it (RealIo.allow(\"java."), why);
        String through = program.equals("eventHandler") ? "ProcessBuilder.start" : "ProcessHandle.allProcesses";
        assertTrue(program.equals("farBelow") || why.contains("through java.lang." + through), why);
    }

    /** The JDK opened a host's jar for these, and kept it open: later runs in the JVM read it too. */
    @org.junit.jupiter.params.ParameterizedTest
    @Tag("reproducer")
    @org.junit.jupiter.params.provider.ValueSource(strings = {"serviceOf", "bundleOf"})
    void aHostsJarIsNotReadThroughALoaderOfTheProgram(
            String program, @org.junit.jupiter.api.io.TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.NEVER) java.nio.file.Path host)
            throws Exception {
        java.nio.file.Path jar = host.resolve("host.jar");
        try (var out = new java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(jar))) {
            out.putNextEntry(new java.util.zip.ZipEntry("bundle.properties"));
            out.write("k=the host's".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.putNextEntry(new java.util.zip.ZipEntry("META-INF/services/java.lang.Runnable"));
        }
        String why = Scenario.of(examples.io.NobodysFrames.class, program, jar.toUri().toString())
                .run(Oracle.usual())
                .label();
        assertTrue(why.startsWith("UNSUPPORTED(real I/O (the host's files)"), why);
        assertTrue(why.contains("from examples.io.NobodysFrames." + program + "("), why);
    }

    /** What the message of such a stop says to do is enough. */
    @Test
    void aCallThatNoFrameExplainsCanBeAllowed() {
        Outcome allowed = Scenario.of(examples.io.NobodysFrames.class, "methodHandle")
                .realIo(RealIo.DEFAULT.allow("java.lang.ProcessHandle.allProcesses"))
                .run(Oracle.usual());
        assertEquals("done", allowed.label());
    }

    /** JDK 25's bean for its AOT cache was the host JVM's, whose recording a run could end. A run's JVM has none. */
    @Test
    @Tag("reproducer")
    void theJvmsAotCacheIsNotTheHosts() {
        assertEquals("none", escapes("aotCache"));
    }

    /** The program's method reference was no frame of its own, and the call was taken for determino's. */
    @Test
    @Tag("reproducer")
    void aThreadThatRunsAJdkMethodAloneIsStopped() {
        String why = failure(RealIo.DEFAULT, "threadOfTheJdks");
        assertTrue(why.contains("through java.lang.ProcessHandle.allProcesses, from examples.io.Escapes("), why);
    }

    /**
     * A native library that isn't there is missing, as on any JVM: Tomcat looks for its own and goes on without, and every
     * Spring Boot web server with it. The run ended UNSUPPORTED.
     */
    @Test
    @Tag("reproducer")
    void aNativeLibraryThatIsNotThereIsMissing() {
        assertEquals(
                "Can't load library: /opt/tomcat/bin/libtcnative-2.so; no tcnative-2 in java.library.path: "
                        + "; no tcnative-2 in java.library.path: ",
                Scenario.of(NativeLibraries.class, "missing").run(Oracle.usual()).label());
    }

    /** One that is there is real native code, which no run controls; and so may be one that a class loader says is there. */
    @Test
    void aNativeLibraryThatIsThereIsRefused() {
        for (String program : new String[] {"unpacked", "foundByItsLoader"}) {
            Outcome o = Scenario.of(NativeLibraries.class, program).run(Oracle.usual());
            assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.label());
            assertTrue(o.detail().contains("native code"), o.detail());
        }
    }

    @Test
    void theHostsStateIsReportedByDefaultAndFailsWhenStrict() {
        assertEquals("1", finished(RealIo.DEFAULT, "vmOption"));
        assertTrue(RealIoGuard.sites().keySet().stream().anyMatch(s -> s.caller().startsWith("examples.io.Escapes.vmOption(")),
                RealIoGuard.sites().toString());
        String why = failure(RealIo.STRICT, "vmOption");
        assertTrue(why.contains("the host machine's state"), why);
        assertTrue(why.contains("from examples.io.Escapes.vmOption("), why);
    }

    @Test
    void offTurnsOffTheChecksAndNothingElse() {
        // The agent does more than check: it names a run's lambdas, and keeps the JDK's clock, zone and locale the
        // run's. With the checks off it was not loaded at all, and a lambda's name carried a host address again.
        String label = Scenario.main(examples.machine.LambdaName.class).realIo(RealIo.OFF).run(Oracle.usual()).label();
        assertTrue(label.matches("count=1 lambda=examples\\.machine\\.LambdaName\\$\\$Lambda\\$\\d+"), label);
    }

    @Test
    void anAllowedSiteRuns() {
        assertEquals("1", finished(RealIo.DEFAULT.allow("java.lang.ProcessHandle."), "processes"));
        assertEquals("1", finished(RealIo.STRICT.allow("examples.io.Escapes.processes"), "processes"));
    }

    @Test
    void offChecksNothing() {
        assertEquals("1", finished(RealIo.OFF, "processes"));
        assertEquals("1", finished(RealIo.REPORT, "processes"));
    }

    @Test
    void classLoadingAndTheSimulatedWorldAreNotRealIo() {
        assertEquals("ok2", finished(RealIo.STRICT, "quiet"));
        assertEquals("hello", finished(RealIo.STRICT, "bundle"));
        // The run's resolver, network interfaces and disk answer these, not the host's.
        assertEquals("false", finished(RealIo.STRICT, "urlEquals"));
        assertEquals("2", finished(RealIo.STRICT, "networkInterfaces"));
        assertEquals("file:/usr file:/nowhere/x", finished(RealIo.STRICT, "fileToUri"));
    }

    @Test
    void threadsOutsideARunAreNotChecked() {
        assertEquals(Outcome.Kind.UNSUPPORTED, run(RealIo.STRICT, "processes").kind());
        assertTrue(ProcessHandle.allProcesses().count() > 0);
    }

    /** As {@code determino.edition} and {@code determino.memoryModel} are: any case. */
    @Test
    void thePropertyIsReadInAnyCase() {
        String before = System.getProperty("determino.realIo");
        System.setProperty("determino.realIo", "Strict");
        try {
            assertEquals(RealIo.STRICT, RealIo.fromProperty());
        } finally {
            if (before == null) {
                System.clearProperty("determino.realIo");
            } else {
                System.setProperty("determino.realIo", before);
            }
        }
    }

    @Test
    void anUnknownPropertyValueIsRefused() {
        String before = System.getProperty("determino.realIo");
        System.setProperty("determino.realIo", "sometimes");
        try {
            assertFalse(org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, RealIo::fromProperty)
                    .getMessage().isEmpty());
        } finally {
            if (before == null) {
                System.clearProperty("determino.realIo");
            } else {
                System.setProperty("determino.realIo", before);
            }
        }
    }

    private static String escapes(String method) {
        Outcome o = Scenario.of(Escapes.class, method).run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        return o.label();
    }

    @Test
    void whatWouldReachTheHostIsTheRunsOrRefused() {
        // URL.equals compares hosts by the run's addresses, never the host's resolver. Timed from a warm start, as a JVM's
        // first run takes seconds; warmed by another program, as the host may remember a lookup that failed.
        Scenario.of(Escapes.class, "scannerOnAPath").run(Oracle.usual());
        long t = System.nanoTime();
        assertEquals("false", escapes("urlEquals"));
        assertTrue(System.nanoTime() - t < 5_000_000_000L, "the lookup ran?");
        // Scanner(Path) opens the node's own disk, which has no /etc/hostname: with the JDK's own
        // NoSuchFileException, as Files.newInputStream throws on a JVM (it said FileNotFoundException).
        Outcome scanner = Scenario.of(Escapes.class, "scannerOnAPath").run(Oracle.usual());
        assertTrue(scanner.label().contains("java.nio.file.NoSuchFileException: /etc/hostname"), scanner.label());
        // java.util.logging is the run's, inside: its FileHandler writes to the node's own disk.
        assertEquals("wrote true", escapes("fileHandler"));
        assertEquals("2", escapes("networkInterfaces"));
        assertEquals("null 0", escapes("jaas"));
        assertEquals("1", escapes("vmOption"));
        assertEquals("hello", escapes("bundle"));
        // The host's /usr is a directory; the node's disk has no /usr.
        assertEquals("file:/usr file:/nowhere/x", escapes("fileToUri"));
        assertEquals("ok2", escapes("quiet"));
    }
}
