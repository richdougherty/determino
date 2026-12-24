package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import examples.faults.Basics;
import examples.faults.CollectionHunt;
import examples.litmus.Litmus;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Test;

/**
 * Where injected faults strike, and what they find. A directed fault (the {@code n}th allocation at a site) and a
 * fault budget are oracles here, over the {@code Resolve} choices {@code Scenario.faults} makes at each allocation.
 */
class FaultsTest {
    /** The usual order, failing the first {@code budget} fault choices. */
    static Oracle firstFaults(int budget) {
        int[] left = {budget};
        return new Oracle() {
            @Override
            public int next(Choice.Next c) {
                return 0;
            }

            @Override
            public int resolve(Choice.Resolve c) {
                return c.options().get(0).equals("succeeds") && left[0]-- > 0 ? 1 : 0;
            }
        };
    }

    private static String run(Scenario s, Oracle o) {
        Outcome out = s.run(o);
        return out.label();
    }

    private static Scenario basics(String method) {
        return Scenario.of(Basics.class, method);
    }

    /**
     * The usual order, failing exactly the {@code occurrence}th allocation whose choice names {@code site} (for
     * example {@code "new java.util.concurrent.ConcurrentHashMap$ForwardingNode"}), or none.
     */
    static Oracle faultAt(String site, int occurrence) {
        String name = site.startsWith("new ") ? site.substring(4) : site;
        String simple = name.substring(name.lastIndexOf('.') + 1);
        int[] seen = {0};
        return new Oracle() {
            @Override
            public int next(Choice.Next c) {
                return 0;
            }

            @Override
            public int resolve(Choice.Resolve c) {
                if (!c.what().startsWith("allocation of ")) {
                    return 0;
                }
                String what = c.what().substring("allocation of ".length());
                String of = what.contains(" at ") ? what.substring(0, what.indexOf(" at ")) : what;
                boolean match = of.equals(name) || of.equals(simple) || of.equals("new " + name) || of.equals("new " + simple);
                return match && ++seen[0] == occurrence ? 1 : 0;
            }
        };
    }

    @Test
    void outOfMemoryStrikesAtAllocationsUpToTheBudget() {
        Scenario oom = basics("allocations").faults(1, "*", Fault.OUT_OF_MEMORY);
        assertEquals("1 Java heap space (injected by determino)", run(oom, firstFaults(1)));
        assertEquals("3 Java heap space (injected by determino)", run(oom, firstFaults(3)));
        assertEquals("0 ", run(basics("allocations"), Oracle.usual()));
        // With no budget, a probability of one fails every allocation.
        assertEquals("5 Java heap space (injected by determino)", run(oom, Oracle.random(0, 0)));
    }

    /** INTERNAL_ERROR: between any two steps, before a field's read or its write: the update half done or not at all. */
    @Test
    void anAsynchronousVmErrorStrikesAtAnyAccess() {
        Scenario s = basics("accesses").faults(1, "*", Fault.INTERNAL_ERROR);
        assertEquals("0 failed, counter 5", run(basics("accesses"), Oracle.usual()));
        assertEquals("1 failed, counter 4", run(s, firstFaults(1)));
        assertEquals("2 failed, counter 3", run(s, firstFaults(2)));
    }

    @Test
    void stackOverflowStrikesOnEnteringAMethod() {
        assertEquals("THREW(main: java.lang.StackOverflowError: injected by determino) ",
                run(basics("calls").faults(1, "*", Fault.STACK_OVERFLOW), Oracle.random(0, 0)));
    }

    @Test
    void aFailedStaticInitialiserIsRemembered() {
        assertEquals("InjectedInitFailure NoClassDefFoundError",
                run(basics("classInit").faults(1, "*", Fault.CLASS_INIT), firstFaults(1)));
    }

    @Test
    void aThreadThatFailsToStartStaysNew() {
        assertEquals("not started: NEW, true", run(basics("threadStart").faults(1, "*", Fault.THREAD_START), firstFaults(1)));
    }

    @Test
    void faultsCanBeKeptOffTheHarnessThread() {
        assertEquals("0 ", run(basics("allocations").faults(1, "!main", Fault.OUT_OF_MEMORY), Oracle.random(0, 0)));
    }

    // ---- dependency ordering: the JDK relies on it ----

    @Test
    void theJdkSkipListIsConsistentWithDependencyOrdering() {
        Scenario jdk = Scenario.of(CollectionHunt.class, "scenario", "ConcurrentSkipListMap").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY);
        Set<String> seen = new TreeSet<>();
        for (int seed = 0; seed < 30; seed++) {
            seen.add(jdk.memoryModel(MemoryModel.JMM).dependencyOrdering().run(Oracle.random(seed, 0.3)).label());
        }
        assertEquals(Set.of("consistent"), seen);
        // By the JMM's letter a plain read of a CAS-published node may see its val as null, and the map's iteration
        // finds what it shouldn't. JMM keeps the letter for the program's code only: the JDK's own classes, written
        // for the dependency ordering every JVM gives, get it (a JDK-only mode; it used to fail here within 300 seeds).
        for (int seed = 0; seed < 300; seed++) {
            // The letter for the program's code: without the dependency ordering 2026-12-typical gives it.
            seen.add(jdk.memoryModel(MemoryModel.JMM).dependencyOrdering(false).run(Oracle.random(seed, 0.3)).label());
        }
        assertEquals(Set.of("consistent"), seen);
    }

    /**
     * The skip list's lost insert, in small (JDK 25, seeds 267 and 519 of the test above): {@code unlinkNode} read the
     * successor from a marker node plainly and compare-and-set it into the predecessor's {@code next}; {@code doPut}
     * read that field back, its own write, and read the successor's {@code val} as null. The write carries what its
     * writer's loads of the reference saw (data;rfi), so the read back sees what the node's publisher released.
     * LitmusTest's {@code dependencyOrdering} has the same cases with the other models.
     */
    @Test
    void aReferencePassedOnThroughAWriteKeepsItsDependencyOrdering() {
        for (String test : new String[] {"MP_releaseDependencyPassedOn", "WRC_releaseDependency"}) {
            Set<String> outcomes = Scenario.of(Litmus.class, test).memoryModel(MemoryModel.JMM).dependencyOrdering()
                    .explore(3, Reduction.NEEDED_DEPARTURES).outcomes().keySet();
            assertEquals(Set.of("1 1", "0 -1"), outcomes, test);
        }
    }
}
