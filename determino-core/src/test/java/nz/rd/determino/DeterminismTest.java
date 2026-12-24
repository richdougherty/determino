package nz.rd.determino;

import java.time.Duration;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.internal.sandbox.Program;
import org.junit.jupiter.api.Test;

/**
 * The same oracle gives the same run, twice, identically, and its schedule replays strictly. Larger programs reach
 * more of the JDK, where a real identity hash or a host thread can leak in, so this runs a few of the biggest.
 * {@code hashSalt} varies identity hashes and seeds, deterministically. Reflection lists a class's members in one
 * order in every process.
 */
public class DeterminismTest {
    static void assertDeterministic(long seed, Scenario s) {
        Outcome a = s.run(Oracle.random(seed, 0.3));
        Outcome b = s.run(Oracle.random(seed, 0.3));
        assertEquals(a.label(), b.label(), "seed " + seed);
        assertEquals(a.steps(), b.steps(), "seed " + seed + ": " + a.label());
        assertEquals(a.schedule(), b.schedule(), "seed " + seed);
        assertEquals(a.traceHash(), b.traceHash(), "seed " + seed + ": the same steps, by the same threads, at the same places");
        assertNotEquals(Outcome.Kind.DIVERGED, a.kind(), a.label());
        Outcome replayed = s.replay(a.schedule());
        assertEquals(a.label(), replayed.label(), "seed " + seed + ": its schedule replays");
        assertEquals(a.steps(), replayed.steps(), "seed " + seed + ": its schedule replays step for step");
        assertEquals(a.traceHash(), replayed.traceHash(), "seed " + seed + ": its schedule replays the same steps");
    }

    @Test
    void theJdksExecutorsAndMaps() {
        assertDeterministic(0, Scenario.of(examples.juc.InterruptHunt.class, "scenario", "ThreadPoolExecutor").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY));
        assertDeterministic(0, Scenario.of(examples.faults.CollectionHunt.class, "scenario", "ConcurrentSkipListMap").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY));
    }

    @Test
    void hashCollectionsOfIdentityHashedKeys() {
        // Thread, array and Class keys hash by identity; the JDK's collections, run as they are, would use the real
        // identity hash and iterate differently every run.
        for (String m : new String[] {"threads", "arrays", "classes", "immutables", "hostImmutables"}) {
            assertDeterministic(0, Scenario.of(examples.HashOrders.class, m));
        }
    }

    @Test
    void hashCollectionsTheJdkBuildsOfIdentityHashedKeys() {
        assertDeterministic(0, Scenario.of(examples.HashOrders.class, "collectors"));
        // Brought inside, a ConcurrentHashMap hashes as the run does.
        assertDeterministic(0, Scenario.of(examples.HashOrders.class, "atomics").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY));
    }

    /** Left outside, it is still a copy inside for its hashes (as HashMap is): the run's identity hashes, the same order every run. */
    @Test
    void theRealConcurrentHashMapOfIdentityHashedKeys() {
        assertDeterministic(0, Scenario.of(examples.HashOrders.class, "atomics"));
    }

    @Test
    void theJdksOwnImmutableSetsAreTheRunsOwn() {
        // A Set.of the JDK builds (Charset.aliases()) would iterate in an order salted per host process.
        String r = Scenario.of(examples.HashOrders.class, "hostImmutables").run(Oracle.usual()).label();
        // The sandbox's own set, not the host's: the run's copy of ImmutableCollections (java.util is always inside).
        assertTrue(r.contains(" true "), "the same set from two calls: " + r);
        // The order follows the salt and the contents: across salts, not always the same.
        Set<String> orders = new HashSet<>();
        for (long salt = 0; salt < 6; salt++) {
            orders.add(Scenario.of(examples.HashOrders.class, "hostImmutables").hashSalt(salt).run(Oracle.usual()).label());
        }
        assertTrue(orders.size() > 1, orders.toString());
    }

    @Test
    void theNetwork() {
        assertDeterministic(0, Scenario.of(examples.net.Retries.class, "scenario", "NAIVE").networkLatency(Duration.ZERO, Duration.ofMillis(30)));
        assertDeterministic(0, Scenario.of(examples.net.EventLoop.class, "scenario", "NONE"));
    }

    @Test
    void javaTimeReadsTheVirtualClock() {
        // The epoch is 2000-01-01; a 1.5 s sleep is exactly 1.5 s; zones as asked.
        Scenario s = Scenario.of(examples.Times.class, "now");
        assertEquals("2000-01-01T00:00:00Z 2000-01-01T00:00:01.500Z 1500ms 2000-01-01T00:00:01.500 Pacific/Auckland true true",
                s.run(Oracle.usual()).label());
        assertDeterministic(0, s);
    }

    @Test
    void reflectionGivesMethodsAndConstructorsInOneOrder() {
        // Sorted by name, then parameter types: the same in every process (HotSpot's own order isn't). And without
        // what the sandbox added: its helpers and its identity hashCode().
        assertEquals("getA0,getB0,setM1String,setM1int,setZ1int,new,newString,newint public=true declares hashCode: no, hashCode from Object",
                Scenario.of(examples.ReflectionOrder.class, "report").run(Oracle.usual()).label());
    }

    /** Runs to compare between JVMs, by name. */
    private static final Map<String, Supplier<Scenario>> ACROSS_JVMS = new LinkedHashMap<>();

    static {
        ACROSS_JVMS.put("lost update", () -> Scenario.main(examples.LostUpdate.class));
        ACROSS_JVMS.put("executor", () -> Scenario.of(examples.juc.InterruptHunt.class, "scenario", "ThreadPoolExecutor").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY));
        ACROSS_JVMS.put("skip list", () -> Scenario.of(examples.faults.CollectionHunt.class, "scenario", "ConcurrentSkipListMap").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY));
        for (String m : new String[] {"threads", "arrays", "classes", "immutables", "hostImmutables", "collectors", "atomics"}) {
            ACROSS_JVMS.put("hash orders " + m, () -> Scenario.of(examples.HashOrders.class, m));
        }
        ACROSS_JVMS.put("retries", () -> Scenario.of(examples.net.Retries.class, "scenario", "NAIVE").networkLatency(Duration.ZERO, Duration.ofMillis(30)));
        ACROSS_JVMS.put("event loop", () -> Scenario.of(examples.net.EventLoop.class, "scenario", "NONE"));
        ACROSS_JVMS.put("times", () -> Scenario.of(examples.Times.class, "now"));
        ACROSS_JVMS.put("reflection", () -> Scenario.of(examples.ReflectionOrder.class, "report"));
    }

    private static final String RUN = "run: ";

    /** Each of {@link #ACROSS_JVMS} under two seeds: what it printed, how many steps it took and their trace. */
    private static List<String> runs() {
        List<String> out = new ArrayList<>();
        ACROSS_JVMS.forEach((name, scenario) -> {
            for (long seed = 0; seed < 2; seed++) {
                Outcome o = scenario.get().run(Oracle.random(seed, 0.3));
                out.add(name + " seed " + seed + ": " + o.steps() + " steps, trace " + Long.toHexString(o.traceHash()) + ", " + o.label());
            }
        });
        return out;
    }

    public static void main(String[] args) {
        runs().forEach(r -> System.out.println(RUN + r));
    }

    /**
     * A run is the same in another JVM: one with other identity hashes ({@code -XX:hashCode=2} makes every one 1),
     * other addresses and another start. Anything a run reads from the JVM it happens to be in shows here as a
     * different step somewhere, whatever the run printed.
     */
    @Test
    void aRunIsTheSameInAnotherJvmWhateverItsIdentityHashes() throws Exception {
        Process plain = child();
        Process hashed = child("-XX:+UnlockExperimentalVMOptions", "-XX:hashCode=2");
        List<String> here = runs();
        assertEquals(here, runsOf(plain), "in another JVM");
        assertEquals(here, runsOf(hashed), "in a JVM whose identity hashes are all 1");
    }

    private static Process child(String... options) throws IOException {
        List<String> command = new ArrayList<>();
        command.add(Paths.get(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(List.of(options));
        System.getProperties().forEach((k, v) -> { // What this build chose for every run: the edition, say.
            if (k.toString().startsWith("determino.")) {
                command.add("-D" + k + "=" + v);
            }
        });
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), DeterminismTest.class.getName()));
        return new ProcessBuilder(command).redirectErrorStream(true).start();
    }

    private static List<String> runsOf(Process child) throws Exception {
        String all = new String(child.getInputStream().readAllBytes());
        assertEquals(0, child.waitFor(), all);
        return all.lines().filter(l -> l.startsWith(RUN)).map(l -> l.substring(RUN.length())).toList();
    }
}
