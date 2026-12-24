package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.MalformedURLException;
import java.net.URL;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * What a JVM keeps in statics of its own, which a program may set: each run's are its own. Set in the host's JVM,
 * the run's objects would outlive it there, the host would call the run's code on its own threads, and the next run
 * couldn't set its own.
 */
@Tag("reproducer")
class HostStaticsTest {
    private static String run(String method) {
        return Scenario.of(examples.env.HostStatics.class, method).run(Oracle.usual()).label();
    }

    private static String leftBehind(String method) {
        return Scenario.of(examples.env.LeftBehind.class, method).run(Oracle.usual()).label();
    }

    @Test
    void aUrlStreamHandlerFactoryIsTheRunsAndNeverTheHosts() {
        // Before: the first run set the host JVM's factory; the second got "Error: factory already defined".
        String expected = "content of run://a/1; content of run://b/2; content of run://c:80/3; content of run://d/4;"
                + " content of run://e/5; factory already defined; file";
        assertEquals(expected, run("urlFactory"));
        assertEquals(expected, run("urlFactory"));
        assertThrows(MalformedURLException.class, () -> new URL("run://host/"));
    }

    @Test
    void aProxyPortThatIsntANumberIsTheDefaultPort() {
        assertEquals("[HTTP @ x/<unresolved>:80]", run("badProxyPort"));
    }

    @Test
    void theNetworkingDefaultsAreTheRuns() {
        java.net.ProxySelector proxies = java.net.ProxySelector.getDefault();
        String expected = "before: proxies false cookies null cache null auth null follow true jar caches true ttl null;"
                + " after: true true true true true follow false jar caches false ttl 7";
        assertEquals(expected, run("networkDefaults"));
        // Before: the second run started with the first's (the host JVM's) cookie handler, cache, authenticator...
        assertEquals(expected, run("networkDefaults"));
        assertSame(proxies, java.net.ProxySelector.getDefault());
        assertNull(java.net.CookieHandler.getDefault());
        assertNull(java.net.ResponseCache.getDefault());
        assertTrue(java.net.HttpURLConnection.getFollowRedirects());
        assertTrue(java.net.URLConnection.getDefaultUseCaches("jar"));
        assertNull(java.security.Security.getProperty("networkaddress.cache.ttl"));
    }

    @Test
    void theLoginConfigurationIsTheRuns() {
        // Before: the second run started with the first's Configuration ("[Ljavax.security.auth.login.AppConfigurationEntry;@... 0"),
        // so a server started by a later run then never took a connection.
        Scenario s = Scenario.of(examples.io.Escapes.class, "jaas");
        assertEquals("null 0", s.run(Oracle.usual()).label());
        assertEquals("null 0", s.run(Oracle.usual()).label());
    }

    /** They were of the host user's {@code ~/.java.login.config}, and a file that the program named wasn't read. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.api.Tag("reproducer")
    @org.junit.jupiter.params.provider.ValueSource(strings = {"none", "ofAFile", "ofAFileThatIsNotThere"})
    void theLoginsAreOfTheRunsFiles(String program) throws Exception {
        String expected =
                switch (program) {
                    case "none" -> "none";
                    case "ofAFile" -> "1 com.sun.security.auth.module.UnixLoginModule {debug=true}, by its URL"
                            + " 1 com.sun.security.auth.module.UnixLoginModule {debug=true}";
                    default -> "java.lang.SecurityException: java.io.IOException: /none/logins.conf (No such file or directory)";
                };
        if (java.io.File.separatorChar == '/') {
            assertEquals(expected, examples.jdk.Logins.class.getMethod(program).invoke(null), "on this JVM");
        }
        assertEquals(
                expected,
                Scenario.of(examples.jdk.Logins.class, program).run(Oracle.usual()).label());
    }

    @Test
    void theStandardStreamsAreTheRuns() {
        java.io.PrintStream out = System.out;
        java.io.PrintStream err = System.err;
        Thread.UncaughtExceptionHandler handler = Thread.getDefaultUncaughtExceptionHandler();
        Outcome o = Scenario.of(examples.env.HostStatics.class, "streams").run(Oracle.usual());
        // Before: "captured" went to the host's standard output, and the read of System.in waited on the host's.
        assertEquals(java.util.List.of("to the run's output", "out captured, in -1 then 42"), o.output());
        assertEquals("left", run("leaveStreamsAndHandler"));
        assertSame(out, System.out);
        assertSame(err, System.err);
        assertSame(handler, Thread.getDefaultUncaughtExceptionHandler());
    }

    @Test
    void aJvmWideStaticTheJdksCodeReadsIsRefusedByName() {
        // Before: FINISHED, and the run's provider was the host JVM's.
        Outcome o = Scenario.of(examples.env.HostStatics.class, "addProvider").run(Oracle.usual());
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.label());
        assertTrue(o.detail().contains("Security.addProvider"), o.detail());
        assertNull(java.security.Security.getProvider("Run"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "Preferences.userRoot", "Introspector.setBeanInfoSearchPath", "NamingManager.setInitialContextFactoryBuilder",
        "RMISocketFactory.setSocketFactory", "IIORegistry.deregisterAll", "UIManager.put",
        "KeyboardFocusManager.setCurrentKeyboardFocusManager", "ToolTipManager.setInitialDelay",
        "FlightRecorder.getFlightRecorder", "new Recording", "AudioSystem.getMixerInfo", "FileSystem.getFileStores",
        "a FileChannel on standard output or error", "a FileChannel on standard input"
    })
    @org.junit.jupiter.api.Tag("reproducer")
    void whatAJvmKeepsForAllItsCodeIsRefusedByName(String what) {
        Outcome o = Scenario.of(examples.env.HostStatics.class, "jvmWide", what).run(Oracle.usual());
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.label());
        assertTrue(o.detail().startsWith(what), o.detail());
    }

    /** Before: UNSUPPORTED, with any program that uses Netty 4.2's allocators. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void aRunHasNoFlightRecorder() {
        assertEquals("available false, initialized false", run("flightRecorder"));
    }

    /** Every hook that takes just what its method does is found by reflection and handles, of static methods and of objects'. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void aHooksMethodCalledByReflectionIsTheRunsToo() {
        String first = run("hooksReflected");
        assertEquals(first, run("hooksReflected"), "the same in each run");
        assertTrue(first.endsWith(" 3 3 1 1 true true"), first);
    }

    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void aCallByReflectionOrAHandleIsTheRunsToo() {
        java.util.Locale before = java.util.Locale.getDefault();
        try {
            assertEquals("ja_JP /home/guest null v true 0", run("reflected"));
            assertEquals(before, java.util.Locale.getDefault());
            assertNull(System.getProperty("of.a.run"));
            for (boolean handle : new boolean[] {false, true}) {
                Outcome o = Scenario.of(examples.env.HostStatics.class, "refusedReflected", handle).run(Oracle.usual());
                assertTrue(o.label().startsWith("UNSUPPORTED(Introspector.setBeanInfoSearchPath"), o.label());
            }
        } finally {
            java.util.Locale.setDefault(before);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"Runtime.exec", "java.nio.file.Files.readSymbolicLink", "new Recording"})
    @org.junit.jupiter.api.Tag("reproducer")
    void whatIsRefusedIsRefusedByReflectionToo(String what) {
        for (boolean handle : new boolean[] {false, true}) {
            Outcome o = Scenario.of(examples.env.HostStatics.class, "refusedReflected", what, handle).run(Oracle.usual());
            assertTrue(o.label().startsWith("UNSUPPORTED(" + what), handle + ": " + o.label());
        }
    }

    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void theImageCachesSettingsAreTheRuns() {
        boolean before = javax.imageio.ImageIO.getUseCache();
        assertEquals("false null, then true /, console null", run("imageCache"));
        assertEquals("false null, then true /, console null", run("imageCache"));
        assertEquals(before, javax.imageio.ImageIO.getUseCache());
        assertNull(javax.imageio.ImageIO.getCacheDirectory());
    }

    @Test
    void theJdksLoggingIsTheRuns() {
        java.util.logging.Logger root = java.util.logging.Logger.getLogger("");
        java.util.logging.Level level = root.getLevel();
        java.util.logging.Handler[] handlers = root.getHandlers();
        try {
            // Before: the host's root level went from INFO to OFF, and the next run started with OFF.
            assertEquals("INFO 1, then OFF", run("rootLogger"));
            assertEquals("INFO 1, then OFF", run("rootLogger"));
            assertEquals(level, root.getLevel());
            assertEquals(java.util.List.of(handlers), java.util.List.of(root.getHandlers()));
        } finally {
            root.setLevel(level);
        }
    }

    @Test
    void aRunsLoggingIsConfiguredAndHandledInside() {
        java.util.logging.Logger root = java.util.logging.Logger.getLogger("");
        java.util.List<java.util.logging.Handler> handlers = java.util.List.of(root.getHandlers());
        Outcome o = Scenario.of(examples.env.HostStatics.class, "logging").run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        // The program's own handler, levels, global and anonymous loggers, System.Logger, each record's caller; then
        // readConfiguration (no handlers, WARNING; app at SEVERE) and updateConfiguration (a console handler again).
        String result = "[FINE seen from examples.env.HostStatics.logging, WARNING global from examples.env.HostStatics.logging,"
                + " SEVERE anonymous from examples.env.HostStatics.logging, WARNING through System.Logger from examples.env.HostStatics.logging];"
                + " WARNING 0 app SEVERE; 1";
        // The installation's configuration, on the node's disk: a console handler on the root, to the run's System.err,
        // on the run's clock. (The update reads the installation's file again: the format read from the stream is gone.)
        String at = "Jan 01, 2000 12:00:00 AM examples.env.HostStatics logging";
        assertEquals(java.util.List.of(at, "INFO: hello {0}", at, "WARNING: global", at, "SEVERE: anonymous", at,
                "WARNING: through System.Logger", at, "SEVERE: after update", result), o.output());
        assertEquals(handlers, java.util.List.of(root.getHandlers()));
    }

    @Test
    void aConfigurationFileIsTheNodesOwn() {
        Outcome o = Scenario.of(examples.env.HostStatics.class, "configFile").run(Oracle.usual());
        assertEquals(java.util.List.of("[FINE] fine, configured", "FINE"), o.output());
    }

    @Test
    void aFileHandlerWritesToTheNodesDisk() {
        // Before: refused ("java.util.logging.FileHandler: the JDK's own file access, on the host's disk").
        assertEquals("true false", run("fileHandler"));
    }

    @Test
    void aRunsLogRecordsAreRecorded() {
        Recording rec = new Recording();
        Scenario.of(examples.env.HostStatics.class, "logging").recordLogs().recording(rec).run(Oracle.usual());
        // Each record a logger let through, by the run's own levels: "not seen" and "dropped" weren't.
        assertEquals(java.util.List.of("hello {0}", "seen", "global", "anonymous", "through System.Logger", "after update"),
                rec.trace().events().stream().map(e -> e.message()).toList(), rec.trace().render());
        assertEquals("app", rec.trace().events().get(0).source());
    }

    @Test
    void runsAtOnceEachHaveTheirOwnLogging() throws Exception {
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        try {
            java.util.List<java.util.concurrent.Future<String>> labels = new java.util.ArrayList<>();
            for (int i = 0; i < 16; i++) {
                long seed = i;
                labels.add(pool.submit(() -> Scenario.of(examples.env.HostStatics.class, "ownLevelsAndHandlers").run(Oracle.random(seed, 0.3)).label()));
            }
            for (java.util.concurrent.Future<String> l : labels) {
                assertEquals("FINEST 2 40", l.get());
            }
        } finally {
            pool.shutdown();
        }
    }

    /** The default TLS context, the MBean servers, the map of content types: each run its own, as a new JVM has them. */
    @Test
    void theNextRunFindsNothingLeft() {
        for (int i = 0; i < 3; i++) {
            assertEquals(
                    "sessions 20480, servers 0, type null, verbose false; then sessions 7, server true, type run/a.zzz",
                    leftBehind("leavesNothing"));
        }
        String hello = leftBehind("defaultTls");
        assertEquals(hello, leftBehind("defaultTls"));
    }

    /** The host JVM's heap, another at every call, is not the run's. */
    @Test
    void theHeapsSizeIsTheRunsNotTheHosts() {
        Scenario s = Scenario.of(examples.env.Memory.class, "runtime");
        assertEquals("268435456 of 268435456, at most 4294967296", s.run(Oracle.usual()).label());
        String precise = s.preciseGc().run(Oracle.usual()).label();
        assertTrue(precise.matches("263\\d{6} of 268435456, at most 4294967296"), precise);
    }

    /** An array of arrays takes the memory of every array it is made with. */
    @Test
    void anArrayOfArraysTakesAllItsMemory() {
        Scenario s = Scenario.of(examples.env.Memory.class, "rows");
        assertEquals("Java heap space", s.heapSize(1 << 20).run(Oracle.usual()).label());
        assertEquals("made", s.heapSize(8 << 20).run(Oracle.usual()).label());
    }
}
