package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.SharedHostClasses;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.internal.jdk.JdkClasses;
import nz.rd.determino.internal.jdk.MutableStatics;
import nz.rd.determino.internal.scope.Treatment;
import org.junit.jupiter.api.Test;

/**
 * The STATELESS check ({@link Program#refusedStateless}): a host class every run shares may have no static state a
 * run could see change, unless the JDK table has reviewed it ({@code audited=}); a run's use of any other ends it,
 * naming the class and the field.
 */
class StatelessTest {
    /**
     * The STATELESS classes with static state no one has reviewed as unseen: real leaks, refused where a run names them.
     * A program's own Chronology, found through ServiceLoader, and its own
     * ZoneRulesProvider would be kept in the host JVM for every later run.
     */
    private static final Map<String, String> REFUSED = Map.of(
            "java/time/chrono/AbstractChronology", "CHRONOS_BY_ID",
            "java/time/zone/ZoneRulesProvider", "PROVIDERS");

    /** Every class of the running JDK, by internal name. */
    private static List<String> jdkClasses() throws IOException {
        Path modules = FileSystems.getFileSystem(URI.create("jrt:/")).getPath("/modules");
        List<String> names = new ArrayList<>();
        try (Stream<Path> ms = Files.list(modules)) {
            for (Path module : ms.toList()) {
                try (Stream<Path> files = Files.walk(module)) {
                    files.map(p -> module.relativize(p).toString())
                            .filter(n -> n.endsWith(".class") && !n.equals("module-info.class"))
                            .map(n -> n.substring(0, n.length() - ".class".length()))
                            .forEach(names::add);
                }
            }
        }
        return names;
    }

    /**
     * Over every STATELESS class of a program: only the known leaks are refused, and every audit names a field the
     * check finds. The audited fields, by class and name.
     */
    private static TreeSet<String> runWide() throws IOException {
        Program p = new Program(StatelessTest.class.getClassLoader());
        Map<String, String> refused = new TreeMap<>();
        TreeSet<String> audited = new TreeSet<>();
        int stateless = 0;
        for (String c : jdkClasses()) {
            if (p.hasSurrogate(c) || !OldTreatments.of(p.view(c)).equals(Treatment.STATELESS)) {
                continue;
            }
            stateless++;
            String why = p.refusedStateless(c);
            if (why != null) {
                refused.put(c, why);
            }
            JdkClasses.Audit audit = JdkClasses.audited(c);
            if (audit != null) {
                for (String f : audit.fields()) {
                    // An audit names fields the check finds: none is stale. A line names the fields of every
                    // supported JDK (ZoneOffset's SECONDS_CACHE on 21 is QUARTER_CACHE on 25), so a field this JDK's
                    // class doesn't have is another JDK's.
                    if (!declares(c, f)) {
                        continue;
                    }
                    assertTrue(MutableStatics.of(c).containsKey(f), c + "." + f + " is audited, but never changes");
                    audited.add(c + "." + f);
                }
            }
        }
        assertTrue(stateless > 300, "STATELESS classes: " + stateless);
        assertEquals(REFUSED.keySet(), refused.keySet(), refused.toString());
        REFUSED.forEach((c, field) -> assertTrue(refused.get(c).contains(" " + field + " "), refused.get(c)));
        return audited;
    }

    /** Whether the running JDK's class (internal name) declares a field of that name. */
    private static boolean declares(String className, String field) {
        try {
            Class.forName(className.replace('/', '.'), false, ClassLoader.getPlatformClassLoader())
                    .getDeclaredField(field);
            return true;
        } catch (ClassNotFoundException | NoSuchFieldException e) {
            return false;
        }
    }

    @Test
    void everyStatelessClassIsCleanOrAuditedButTheKnownLeaks() throws IOException {
        TreeSet<String> audited = runWide();
        // JDK 25: ZoneOffset's SECONDS_CACHE became QUARTER_CACHE, and ThreadLocal has DUMPING_STACK.
        boolean jdk25 = Runtime.version().feature() >= 25;
        assertEquals(jdk25 ? 21 : 20, audited.size(), audited.toString());
        assertEquals(jdk25, audited.contains("java/lang/ThreadLocal.DUMPING_STACK"), audited.toString());
        assertEquals(jdk25, audited.contains("java/time/ZoneOffset.QUARTER_CACHE"), audited.toString());
    }

    @Test
    void mutableStaticsAreFoundAsTheClassFilesWriteThem() {
        assertEquals("written in Clock.currentInstant", MutableStatics.of("java.time.Clock").get("offset"));
        // ZoneOffset's cache by seconds is a map on JDK 21, and on 25 an AtomicReferenceArray by quarter-hour, set by
        // compareAndExchange: by what the class has.
        Map<String, String> zoneOffset = MutableStatics.of("java/time/ZoneOffset");
        if (declares("java/time/ZoneOffset", "QUARTER_CACHE")) {
            assertEquals("changed by compareAndExchange in ZoneOffset.ofTotalSeconds", zoneOffset.get("QUARTER_CACHE"));
        } else {
            assertEquals("changed by putIfAbsent in ZoneOffset.ofTotalSeconds", zoneOffset.get("SECONDS_CACHE"));
        }
        // Integer's digit tables and its cache's array are written only by their initialisers.
        assertEquals(Map.of(), MutableStatics.of("java/lang/Integer"));
        assertEquals(Map.of(), MutableStatics.of("java/lang/Integer$IntegerCache"));
        // An empty array, or Map.ofEntries' map, no code can change, wherever it goes.
        assertNull(MutableStatics.of("java/lang/Throwable").get("UNASSIGNED_STACK"));
        assertNull(MutableStatics.of("java/time/ZoneId").get("SHORT_IDS"));
        // An enum's values, which values() clones.
        assertEquals(Map.of(), MutableStatics.of("java/time/DayOfWeek"));
    }

    @Test
    void anAuditedFieldIsAcceptedAndOnlyThatField() {
        Program p = new Program(StatelessTest.class.getClassLoader());
        assertNull(p.refusedStateless("java/time/ZoneOffset"));
        assertNull(p.refusedStateless("java/lang/String"));
        assertNull(p.refusedStateless("[Ljava/lang/String;"));
        assertNull(p.refusedStateless("java/util/concurrent/locks/ReentrantLock"), "not STATELESS");
        assertEquals(java.util.Set.of("offset"), JdkClasses.audited("java.time.Clock").fields());
    }

    @Test
    void aClassOfTheSandboxsOwnIsNeverStateless() {
        Program p = new Program(StatelessTest.class.getClassLoader());
        assertNotEquals(Treatment.STATELESS, OldTreatments.of(p.view("nz/rd/determino/Sandbox")));
        assertNotEquals(Treatment.STATELESS, OldTreatments.of(p.view("org/objectweb/asm/ClassReader")));
        assertThrows(IllegalStateException.class, () -> Program.statelessRefusal("nz/rd/determino/Sandbox"));
    }

    @Test
    void aRunUsingAnUnreviewedStatelessClassEndsNamingTheClassAndField() {
        Outcome o = Scenario.of(SharedHostClasses.class, "zoneRulesProviders").run(Oracle.usual());
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.toString());
        assertTrue(o.detail().startsWith("java.time.zone.ZoneRulesProvider is the host's class, which every run shares"
                        + " (STATELESS), and its static PROVIDERS may change"),
                o.detail());
    }

    @Test
    void aRunUsingAnAuditedStatelessClassRunsAsUsual() {
        Outcome o = Scenario.of(SharedHostClasses.class, "zoneOffsets").run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        assertEquals("same: true", o.label());
    }

    @Test
    void aRunUsingAThreadLocalRunsAsUsual() {
        // On JDK 25, before DUMPING_STACK was audited, every run that named ThreadLocal ended UNSUPPORTED.
        Outcome o = Scenario.of(SharedHostClasses.class, "threadLocals").run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        assertEquals("initial then set", o.label());
    }
}
