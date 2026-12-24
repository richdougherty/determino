package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.env.HostCaches;
import examples.jdk.MapBins;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import nz.rd.determino.MachineRuns;
import nz.rd.determino.Scenario;
import nz.rd.determino.internal.hostbridge.HostBridge;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A run's monitors ({@link Monitors}) are kept by object, one entry for every object ever locked, until the run ends.
 * A {@code ConcurrentHashMap} copy locks a bin's first node to add to or remove from a bin that isn't empty, and every
 * bin it moves when it grows: so the map grows with the map's work, not with its size. Within a run that is bounded by
 * its steps; across runs, nothing of an earlier run is kept. Pinned as it is. (The out-of-memory kills seen earlier were load, not this.)
 */
class MonitorsSizeTest {
    private static int monitorsAtTheEnd(Scenario s) {
        return monitorsByClass(s).values().stream().mapToInt(n -> n).sum();
    }

    /** The objects the run has monitors for, counted by class: what a wrong number is made of. */
    private static Map<String, Integer> monitorsByClass(Scenario s) {
        Map<String, Integer> byClass = new TreeMap<>();
        Outcome o = MachineRuns.run(s, c -> Machine.of(c).monitors.objects().forEach(m -> byClass.merge(m.getClass().getName(), 1, Integer::sum)));
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        return byClass;
    }

    /** 256 distinct keys: 192 nodes locked, on insertion into a bin that wasn't empty and on each resize. The same each run. */
    @Tag("reproducer")
    @Test
    void aRunKeepsAMonitorForEveryMapNodeItLocked() {
        Scenario s = Scenario.of(MapBins.class, "put", "256");
        assertEquals(192, monitorsAtTheEnd(s));
        assertEquals(192, monitorsAtTheEnd(s), "the second run of the same scenario, on reused classes");
        assertEquals(0, monitorsAtTheEnd(Scenario.of(MapBins.class, "put", "1")), "one key: a CAS into an empty bin");
    }

    /** Today's behaviour: two entries per round, though the map never holds more than two keys. */
    @Tag("reproducer")
    @Test
    void theMonitorsGrowWithTheMapsOperationsNotItsSize() {
        String node = "java.util.concurrent.ConcurrentHashMap$Node";
        assertEquals(Map.of(node, 2 * 64), monitorsByClass(Scenario.of(MapBins.class, "churn", "64")));
        assertEquals(Map.of(node, 2 * 256), monitorsByClass(Scenario.of(MapBins.class, "churn", "256")));
    }

    /** Three runs of a scenario in a JVM of its own, where the first is the first to need what they all use. */
    static final class FirstToAsk {
        public static void main(String[] args) {
            if (args[0].equals("bridge first")) {
                HostBridge.posix_normalize("/a"); // Before the agent defines the class in the boot loader: two of it.
            }
            Scenario s = args.length == 2
                    ? Scenario.of(HostCaches.class, args[1])
                    : Scenario.of(MapBins.class, args[1], args[2]);
            System.out.println(List.of(monitorsAtTheEnd(s), monitorsAtTheEnd(s), monitorsAtTheEnd(s)));
            System.exit(0);
        }

        static String says(String... args) throws Exception {
            List<String> command = new ArrayList<>(List.of(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-XX:+EnableDynamicAgentLoading",
                    "-cp",
                    System.getProperty("java.class.path"),
                    FirstToAsk.class.getName()));
            command.addAll(List.of(args));
            Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            String said = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, p.waitFor(), said);
            return said;
        }
    }

    /**
     * The JDK reads its own files once per JVM, on whichever thread first uses the class that needs them: the locks of those
     * streams are no part of a run. Was: [1, 0, 0], so what a run did went by what the JVM had done before it.
     */
    @Test
    void whatTheJdkReadsOncePerJvmIsNoPartOfTheRun() throws Exception {
        String said = FirstToAsk.says("agent first", "currencies");
        assertTrue(said.lines().toList().contains("[0, 0, 0]"), said);
    }

    /**
     * Nor is what loading the program's classes reads, whichever copy of {@code HostBridge} determino's code has. Was:
     * [132, 128, 128] where it had one of its own, which another test's class could see to by coming first in a JVM.
     */
    @Test
    void loadingTheProgramIsNoPartOfTheRunWhicheverBridgeDeterminoHas() throws Exception {
        String said = FirstToAsk.says("bridge first", "churn", "64");
        assertTrue(said.lines().toList().contains("[128, 128, 128]"), said);
    }

    /** No leak across runs: the machines (and their monitors) of earlier runs of one scenario are collected. */
    @Tag("reproducer")
    @Test
    void anEarlierRunsMonitorsAreCollected() throws InterruptedException {
        Scenario s = Scenario.of(MapBins.class, "put", "256");
        List<WeakReference<Machine>> machines = new ArrayList<>();
        for (int run = 0; run < 6; run++) {
            MachineRuns.run(s, c -> machines.add(new WeakReference<>(Machine.of(c))));
        }
        // The last run's may still be reachable (something keeps the latest run: at most one); none before it.
        List<WeakReference<Machine>> earlier = machines.subList(0, machines.size() - 1);
        for (int i = 0; i < 40 && earlier.stream().anyMatch(r -> r.get() != null); i++) {
            System.gc();
            Thread.sleep(25);
        }
        assertTrue(earlier.stream().allMatch(r -> r.get() == null),
                "kept: " + earlier.stream().map(r -> r.get() != null).toList());
    }
}
