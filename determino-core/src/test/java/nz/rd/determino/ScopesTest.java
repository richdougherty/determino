package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.litmus.Litmus;
import examples.scopes.ArrayCounter;
import examples.scopes.DeepCoherence;
import examples.scopes.LostUpdate;
import java.util.List;
import java.util.Set;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * Settings per scope ({@code dependencyOrdering}, {@code memoryModel(scope, SEQUENTIAL)}, {@code unsteppedArrays}) and the
 * history depth: each changes what a search finds, and the scoped ones find the same bug in the code under test in
 * fewer runs. Searches under {@link Edition#E2026_12_MINIMAL}, so the outcome sets are the bare models'.
 */
class ScopesTest {
    private static Scenario litmus(String test, MemoryModel model) {
        return Scenario.of(Litmus.class, test).edition(Edition.E2026_12_MINIMAL).memoryModel(model);
    }

    private static SearchResult search(Scenario s, int bound) {
        SearchResult r = s.explore(bound, Reduction.NEEDED_DEPARTURES, 50_000);
        assertTrue(r.complete(), s.describe() + ": more than 50,000 runs");
        return r;
    }

    private static Set<String> outcomes(Scenario s, int bound) {
        return search(s, bound).outcomes().keySet();
    }

    // How every setting per scope composes: the closest scope wins; of two as close, the later; the setting for the
    // program's own classes (x(boolean)) where no scope names a class, and never clearing the scopes.

    @Test
    void theRootIsForWhereNoScopeNamesTheClassAndLeavesTheScopes() {
        Scenario mp = litmus("MP", MemoryModel.JMM);
        assertTrue(outcomes(mp, 2).contains("1 0"));
        assertFalse(outcomes(mp.memoryModel("**", MemoryModel.SEQUENTIAL), 2).contains("1 0"), "every field of the program's own classes, as if volatile");
        // A scope that names the class wins over the root, whichever is given first.
        assertTrue(outcomes(mp.memoryModel("**", MemoryModel.SEQUENTIAL).memoryModel("examples.litmus.Litmus", MemoryModel.JMM), 2).contains("1 0"));
        assertTrue(outcomes(mp.memoryModel("examples.litmus.Litmus", MemoryModel.JMM).memoryModel("**", MemoryModel.SEQUENTIAL), 2).contains("1 0"));
        // The run's model given again leaves the scopes as they were.
        assertFalse(outcomes(mp.memoryModel("examples.litmus.*", MemoryModel.SEQUENTIAL).memoryModel(MemoryModel.JMM), 2).contains("1 0"));
    }

    @Test
    void ofTwoScopesTheCloserWinsAndOfTwoAsCloseTheLater() {
        Scenario mp = litmus("MP", MemoryModel.JMM);
        assertFalse(outcomes(mp.memoryModel("examples.litmus.**", MemoryModel.JMM).memoryModel("examples.litmus.*", MemoryModel.SEQUENTIAL), 2).contains("1 0"));
        assertFalse(outcomes(mp.memoryModel("examples.litmus.*", MemoryModel.SEQUENTIAL).memoryModel("examples.litmus.**", MemoryModel.JMM), 2).contains("1 0"),
                "a package is closer than a tree, whatever the order");
        // Given again, a scope's setting is replaced, and moved last.
        Scenario again = mp.memoryModel("examples.litmus.*", MemoryModel.SEQUENTIAL).memoryModel("examples.litmus.*", MemoryModel.JMM);
        assertTrue(outcomes(again, 2).contains("1 0"));
        assertEquals("JMM 2026-12-minimal memoryModel(examples.litmus.*)=JMM", again.describe());
    }

    @Test
    void everySettingPerScopeTakesTheSameForms() {
        Scenario s = litmus("MP", MemoryModel.JMM).memoryModel("**", MemoryModel.SEQUENTIAL).without(Option.UNSTEPPED_ARRAYS, "examples.scopes.*")
                .dependencyOrdering().dependencyOrdering("org.jctools.**").pendingLoads("examples.litmus.*").historyDepth(40);
        assertEquals("JMM 2026-12-minimal memoryModel(**)=SEQUENTIAL pendingLoads(examples.litmus.*) historyDepth=40 dependencyOrdering"
                + " dependencyOrdering(org.jctools.**) unsteppedArrays(examples.scopes.*)=false", s.describe());
        Scenario byName = litmus("MP", MemoryModel.JMM);
        for (String o : List.of("memoryModel(**)=SEQUENTIAL", "unsteppedArrays(examples.scopes.*)=false", "dependencyOrdering=true",
                "dependencyOrdering(org.jctools.**)", "pendingLoads(examples.litmus.*)", "historyDepth=40")) {
            byName = Option.with(byName, o);
        }
        assertEquals(s.describe(), byName.describe());
        assertEquals("JMM 2026-12-minimal", Option.without(Option.with(litmus("MP", MemoryModel.JMM), "unsteppedArrays"), "unsteppedArrays").describe());
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> s.unsteppedArrays("examples#run"));
        assertTrue(e.getMessage().endsWith("matched against the class of the code that does the access"), e.getMessage());
    }

    // dependencyOrdering

    @Test
    void dependencyOrderingInAScopeForbidsTheStaleDependentRead() {
        Scenario jmm = litmus("MP_releaseDependency", MemoryModel.JMM);
        assertTrue(outcomes(jmm, 3).contains("1 0"), "the JMM's letter: the read through the reference may be stale");
        assertFalse(outcomes(jmm.dependencyOrdering("examples.litmus.Litmus$Box"), 3).contains("1 0"));
        assertFalse(outcomes(jmm.dependencyOrdering("examples.litmus.*"), 3).contains("1 0"));
        assertTrue(outcomes(jmm.dependencyOrdering("examples.other.**"), 3).contains("1 0"), "another scope: as the letter");
    }

    @Test
    void dependencyOrderingOffInAScopeUnderJmmDependencies() {
        Scenario deps = litmus("MP_releaseDependency", MemoryModel.JMM).dependencyOrdering();
        assertFalse(outcomes(deps, 3).contains("1 0"));
        assertTrue(outcomes(deps.without(Option.DEPENDENCY_ORDERING, "examples.litmus.Litmus$Box"), 3).contains("1 0"));
        // The closest scope wins: the class's over its package's.
        assertFalse(outcomes(deps.without(Option.DEPENDENCY_ORDERING, "examples.litmus.*").dependencyOrdering("examples.litmus.Litmus$Box"), 3)
                .contains("1 0"));
    }

    @Test
    void dependencyOrderingIsRefusedWhereTheModelOrdersDependenciesAnyway() {
        Scenario sc = litmus("MP_releaseDependency", MemoryModel.SEQUENTIAL).dependencyOrdering("examples.litmus.*");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> search(sc, 1));
        assertTrue(e.getMessage().startsWith("dependencyOrdering() needs the Java memory model"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> sc.dependencyOrdering("examples.litmus.Litmus#run"));
        assertThrows(IllegalArgumentException.class, () -> sc.dependencyOrdering("examples..x"));
    }

    @Test
    void scopedSettingsAreInDescribeAndByName() {
        Scenario s = litmus("MP", MemoryModel.JMM).dependencyOrdering("org.jctools.**").without(Option.DEPENDENCY_ORDERING, "java.util.concurrent.*")
                .memoryModel("examples.lib.*", MemoryModel.SEQUENTIAL).unsteppedArrays("examples.lib.Checksum").historyDepth(40);
        assertEquals("JMM 2026-12-minimal memoryModel(examples.lib.*)=SEQUENTIAL historyDepth=40 dependencyOrdering(org.jctools.**) dependencyOrdering(java.util.concurrent.*)=false"
                + " unsteppedArrays(examples.lib.Checksum)", s.describe());
        Scenario byName = Option.with(Option.with(Option.with(Option.with(Option.with(litmus("MP", MemoryModel.JMM), "historyDepth=40"),
                "dependencyOrdering(org.jctools.**)"), "dependencyOrdering(java.util.concurrent.*)=false"), "memoryModel(examples.lib.*)=SEQUENTIAL"),
                "unsteppedArrays(examples.lib.Checksum)");
        assertEquals(s.describe(), byName.describe());
    }

    // memoryModel per scope

    @Test
    void sequentialFieldsHaveNoStaleReads() {
        Scenario mp = litmus("MP", MemoryModel.JMM);
        assertTrue(outcomes(mp, 3).contains("1 0"));
        assertEquals(Set.of("0 0", "0 1", "1 1"), outcomes(mp.memoryModel("examples.litmus.Litmus$Shared", MemoryModel.SEQUENTIAL), 3));
        Scenario sb = litmus("SB", MemoryModel.X86_64);
        assertTrue(outcomes(sb, 3).contains("0 0"));
        assertFalse(outcomes(sb.memoryModel("examples.litmus.*", MemoryModel.SEQUENTIAL), 3).contains("0 0"));
    }

    // unsteppedArrays

    @Test
    void unsteppedArraysTakeNoSteps() {
        Scenario s = Scenario.of(ArrayCounter.class, "run").edition(Edition.E2026_12_MINIMAL);
        assertEquals(Set.of("1", "2"), outcomes(s, 2));
        assertEquals(Set.of("2"), outcomes(s.unsteppedArrays("examples.scopes.ArrayCounter"), 2), "no step between the load and the store");
        assertEquals(Set.of("1", "2"), outcomes(s.unsteppedArrays("examples.scopes.lib.*"), 2), "another scope: modelled");
    }

    // The cost: the same bug in the code under test, in fewer runs.

    @Test
    void unsteppedArraysOfALibraryFindTheSameBugInFewerRuns() {
        Scenario s = Scenario.of(LostUpdate.class, "run").edition(Edition.E2026_12_MINIMAL);
        SearchResult all = search(s, 2), scoped = search(s.unsteppedArrays("examples.scopes.lib.*"), 2);
        assertTrue(all.outcomes().containsKey("lost"));
        assertTrue(scoped.outcomes().containsKey("lost"));
        assertTrue(scoped.runs() < all.runs(), "runs " + scoped.runs() + " scoped, " + all.runs() + " not");
        System.out.println("LostUpdate, SC, bound 2: " + all.runs() + " runs, " + scoped.runs() + " with unsteppedArrays(lib)");
    }

    @Test
    void aSequentiallyConsistentLibraryFindsTheSameBugInFewerRuns() {
        Scenario s = Scenario.of(LostUpdate.class, "run").edition(Edition.E2026_12_MINIMAL).memoryModel(MemoryModel.JMM);
        SearchResult all = search(s, 2), scoped = search(s.memoryModel("examples.scopes.lib.*", MemoryModel.SEQUENTIAL), 2);
        assertTrue(all.outcomes().containsKey("lost"));
        assertTrue(scoped.outcomes().containsKey("lost"));
        assertTrue(scoped.runs() < all.runs(), "runs " + scoped.runs() + " scoped, " + all.runs() + " not");
        System.out.println("LostUpdate, JMM, bound 2: " + all.runs() + " runs, " + scoped.runs() + " with memoryModel(lib, SEQUENTIAL)");
    }

    // historyDepth

    @Test
    void aDeeperHistoryReachesCoherenceTheDefaultMisses() {
        Scenario s = Scenario.of(DeepCoherence.class, "run").edition(Edition.E2026_12_MINIMAL).memoryModel(MemoryModel.JMM);
        SearchResult usual = search(s, 2), deep = search(s.historyDepth(40), 2);
        assertFalse(usual.outcomes().containsKey("1 1"), "33 writes to pass: deeper than the default 32");
        assertTrue(deep.outcomes().containsKey("1 1"));
        System.out.println("DeepCoherence, JMM, bound 2: " + usual.runs() + " runs at depth 32, " + deep.runs() + " at 40");
    }

    @Test
    void aShallowerHistoryMissesCoherenceAndCostsFewerRuns() {
        Scenario s = litmus("Co_deep", MemoryModel.JMM);
        SearchResult usual = search(s, 3), shallow = search(s.historyDepth(2), 3);
        assertTrue(usual.outcomes().containsKey("1 1"));
        assertFalse(shallow.outcomes().containsKey("1 1"), "x = 4 has to go before three writes");
        assertTrue(shallow.runs() < usual.runs(), "runs " + shallow.runs() + " at depth 2, " + usual.runs() + " at 32");
        System.out.println("Co_deep, JMM, bound 3: " + usual.runs() + " runs at depth 32, " + shallow.runs() + " at 2");
    }

    /**
     * At the shallowest history, under ARM64 with load buffering, a location keeps a write the model can read as memory
     * is ({@code Arm.Messages.written}): the history is cut after a write, which goes above every promise, so what is
     * kept ends with a write, never with promises alone (the design review's "last-message lookup on an empty list").
     */
    @Test
    void theShallowestHistoryKeepsAWrittenMessageUnderPromises() {
        // Every outcome there is at the usual depth too: none of a run that failed.
        assertEquals(Set.of("0 0", "0 1", "1 0", "1 1"), outcomes(litmus("LB", MemoryModel.ARM64).loadBuffering().historyDepth(1), 3));
        assertEquals(Set.of("0 1", "0 2", "0 3", "0 4", "1 1", "1 2", "1 3", "1 4"),
                outcomes(litmus("Co_deep", MemoryModel.ARM64).loadBuffering().historyDepth(1), 3));
    }

    @Test
    void historyDepthIsRefusedWhereNothingIsStale() {
        Scenario sc = litmus("MP", MemoryModel.X86_64).historyDepth(8);
        assertThrows(IllegalArgumentException.class, () -> search(sc, 1));
        assertThrows(IllegalArgumentException.class, () -> sc.historyDepth(0));
    }
}
