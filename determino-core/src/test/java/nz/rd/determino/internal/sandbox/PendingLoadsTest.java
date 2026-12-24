package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.litmus.Litmus;
import examples.pending.PendingLoadPrograms;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Set;
import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.ModelSetup;
import nz.rd.determino.Option;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Pending loads ({@code Sandbox.pendingLoads}), in seconds: the option's wiring, where a window ends
 * ({@link PendingLoads}), and that a pending load never reads a value its own thread wrote after it in program order.
 * LitmusTest#pendingLoads has the litmus rows.
 */
class PendingLoadsTest {
    private static Scenario of(String method, MemoryModel model) {
        return Scenario.of(PendingLoadPrograms.class, method).edition(Edition.E2026_12_MINIMAL).memoryModel(model);
    }

    private static Scenario of(String method, ModelSetup model) {
        return model.apply(Scenario.of(PendingLoadPrograms.class, method).edition(Edition.E2026_12_MINIMAL));
    }

    private static Set<String> outcomes(Scenario s) {
        SearchResult r = s.explore(3, Reduction.NEEDED_DEPARTURES, 10_000);
        assertTrue(r.complete(), s.describe());
        return r.outcomes().keySet();
    }

    @Test
    void aPendingLoadNeverSeesItsOwnLaterStore() {
        for (ModelSetup m : List.of(ModelSetup.of(MemoryModel.JMM), ModelSetup.of(MemoryModel.ARM64), ModelSetup.typical(MemoryModel.X86_64))) {
            assertEquals(Set.of("0"), outcomes(of("aliasedStore", m).pendingLoads()), m.toString());
            assertEquals(Set.of("0"), outcomes(of("callBetween", m).pendingLoads()), m.toString());
        }
    }

    /** The choice is there: a load left pending is one more run, and only where a window is. */
    @Test
    void aWindowIsOneMoreChoice() {
        SearchResult off = of("aliasedStore", MemoryModel.JMM).explore(3, Reduction.NEEDED_DEPARTURES, 10_000);
        SearchResult on = of("aliasedStore", MemoryModel.JMM).pendingLoads().explore(3, Reduction.NEEDED_DEPARTURES, 10_000);
        assertEquals(off.runs() + 1, on.runs(), off.runs() + " runs off, " + on.runs() + " on");
    }

    @Test
    void anExceptionInTheWindowLeavesNoStalePendingLoad() {
        assertEquals(Set.of("105"), outcomes(of("exceptionInTheWindow", MemoryModel.JMM).pendingLoads()));
        assertEquals(Set.of("105"), outcomes(of("exceptionInTheWindow", MemoryModel.ARM64).pendingLoads()));
    }

    private static MethodNode method(String name) throws IOException {
        try (InputStream in = PendingLoadPrograms.class.getResourceAsStream("PendingLoadPrograms.class")) {
            ClassNode cn = new ClassNode();
            new ClassReader(in).accept(cn, 0);
            return cn.methods.stream().filter(m -> m.name.equals(name)).findFirst().orElseThrow();
        }
    }

    @Test
    void aWindowEndsAtTheFirstPointALoadMayNotPass() throws IOException {
        // Resolved before the branch, not at the use after it.
        List<PendingLoads.Window> w = PendingLoads.windows(method("branch"), f -> true);
        assertEquals(1, w.size());
        assertEquals(Opcodes.IFEQ, w.get(0).resolveBefore().getOpcode());
        // A load with no store before its use, one used at once, and one in a handler's range: none.
        assertEquals(List.of(), PendingLoads.windows(method("noStore"), f -> true));
        assertEquals(List.of(), PendingLoads.windows(method("usedAtOnce"), f -> true));
        assertEquals(List.of(), PendingLoads.windows(method("guarded"), f -> true));
        // Before the call; before the store to the same name.
        assertEquals(Opcodes.INVOKESTATIC, PendingLoads.windows(method("callBetween"), f -> true).get(0).resolveBefore().getOpcode());
        assertEquals(Opcodes.PUTFIELD, PendingLoads.windows(method("aliasedStore"), f -> true).get(0).resolveBefore().getOpcode());
        // A field that isn't plain (volatile, say) ends it before any store.
        assertEquals(List.of(), PendingLoads.windows(method("branch"), f -> f.getOpcode() == Opcodes.GETFIELD));
        // Another local's two slots pass; the use is the load of r.
        w = PendingLoads.windows(method("wide"), f -> true);
        assertEquals(Opcodes.ILOAD, w.get(0).resolveBefore().getOpcode());
    }

    private static String refused(Scenario s) {
        return assertThrows(IllegalArgumentException.class, () -> s.run(Oracle.usual())).getMessage();
    }

    @Test
    void onlyUnderModelsThatLetALoadPassAStore() {
        for (MemoryModel m : MemoryModel.values()) {
            boolean accepted = Option.PENDING_LOADS.accepts(m);
            assertEquals(Set.of(MemoryModel.JMM, MemoryModel.ARM64, MemoryModel.ARM32, MemoryModel.POWER).contains(m), accepted, m.toString());
        }
        // What were the presets HOTSPOT_X86, HOTSPOT_ARM and JMM_DEPENDENCIES take it too.
        for (ModelSetup m : List.of(ModelSetup.typical(MemoryModel.X86_64), ModelSetup.typical(MemoryModel.ARM64), ModelSetup.JMM_DEPENDENCY_ORDERING)) {
            of("aliasedStore", m).pendingLoads().run(Oracle.usual()); // Not refused.
        }
        assertTrue(refused(of("aliasedStore", MemoryModel.SEQUENTIAL).pendingLoads()).startsWith("pendingLoads() needs a memory model"));
        assertTrue(refused(of("aliasedStore", MemoryModel.X86_64).pendingLoads()).endsWith("not X86_64 without it"));
        of("aliasedStore", MemoryModel.SEQUENTIAL).pendingLoads(false).run(Oracle.usual()); // Off is never refused.
    }

    @Test
    void describedAndByName() {
        Scenario lb = Scenario.of(Litmus.class, "LB_computedLocal").edition(Edition.E2026_12_MINIMAL).memoryModel(MemoryModel.JMM);
        assertEquals("JMM 2026-12-minimal pendingLoads", lb.pendingLoads().describe());
        assertEquals("JMM 2026-12-minimal pendingLoads(examples.litmus.Litmus)", lb.pendingLoads("examples.litmus.Litmus").describe());
        assertEquals(lb.pendingLoads().describe(), Option.with(lb, "pendingLoads").describe());
        assertEquals("JMM 2026-12-minimal", Option.without(lb.pendingLoads(), "pendingLoads").describe());
        assertEquals("JMM 2026-12-minimal", lb.pendingLoads().pendingLoads(false).describe());
        assertThrows(IllegalArgumentException.class, () -> lb.pendingLoads("examples.litmus.Litmus#run"));
    }

    /** Per scope: the code of the classes in it, and only those. */
    @Test
    void perScope() {
        Scenario lb = Scenario.of(Litmus.class, "LB_computedLocal").edition(Edition.E2026_12_MINIMAL).memoryModel(MemoryModel.JMM);
        assertTrue(outcomes(lb.pendingLoads("examples.litmus.Litmus")).contains("1 1"));
        assertTrue(outcomes(lb.pendingLoads("examples.litmus.*")).contains("1 1"));
        assertFalse(outcomes(lb.pendingLoads("examples.scopes.**")).contains("1 1"));
    }
}
