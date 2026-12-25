package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.litmus.Litmus;
import java.util.Set;
import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.TestDepth;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Search;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The litmus programs, as compiled: what each may and may not give under SC, TSO, the JMM with and without
 * dependency ordering, and ARM. A weak outcome a model forbids
 * must not be within the bound; one it allows must be.
 */
@Tag("exhaustive") // Minutes at full depth; -Pquick runs it at smoke depth (nz.rd.determino.TestDepth).
class LitmusTest {
    /**
     * {@code X86_64_TYPICAL} and {@code ARM64_TYPICAL}: X86_64 and ARM64 under {@link Edition#E2026_12_TYPICAL}; {@code JMM_DEPENDENCY_ORDERING}: what was JMM_DEPENDENCIES, the
     * JMM with dependency ordering; {@code *_TEARING}: {@code wordTearing()}.
     */
    private enum Model { SEQUENTIAL, X86_64, JMM, JMM_DEPENDENCY_ORDERING, ARM64, JMM_BUFFERING, ARM64_BUFFERING, JMM_INCOHERENT, X86_64_TYPICAL, ARM64_TYPICAL, SEQUENTIAL_TEARING,
        JMM_TEARING, ARM32_TEARING, ARM32, ARM32_BUFFERING, ARM64_TYPICAL_BUFFERING, X86_64_TYPICAL_NO_BUFFERING, ARM64_TYPICAL_NO_BUFFERING,
        /** {@code pendingLoads()} on: under the JMM, with and without dependency ordering and load buffering, ARM, ARM32 and the presets. */
        JMM_PENDING, JMM_DEPENDENCY_ORDERING_PENDING, JMM_BUFFERING_PENDING, ARM64_PENDING, ARM64_BUFFERING_PENDING, ARM32_PENDING,
        X86_64_TYPICAL_PENDING, ARM64_TYPICAL_PENDING,
        /** POWER under 2026-12-minimal, with load buffering, and under the typical edition. */
        POWER, POWER_BUFFERING, POWER_TYPICAL }

    /** {@code cpu} under the typical edition. */
    private static Scenario typical(Scenario s, MemoryModel cpu) {
        return s.memoryModel(cpu).edition(Edition.E2026_12_TYPICAL);
    }

    private static Set<String> outcomes(String test, Model model) {
        return outcomes(test, model, -1);
    }

    /** @param bound the departures to explore within, or -1 for the model's usual */
    private static Set<String> outcomes(String test, Model model, int bound) {
        SearchResult r = search(test, model, bound).run();
        // At smoke depth the search stops early by design: a forbidden outcome not in its first runs.
        assertTrue(r.complete() || TestDepth.smoke(), test + " under " + model + " took more than 50,000 runs");
        assertLabels(test, model, r);
        return r.outcomes().keySet();
    }

    private static void assertLabels(String test, Model model, SearchResult r) {
        for (String o : r.outcomes().keySet()) {
            assertTrue(o.matches("-?\\d+( -?\\d+)*"), test + " under " + model + " ended as: " + o);
        }
    }

    /**
     * Whether some run within the bound gives {@code weak}: by replaying the schedule recorded for the cell (one run;
     * {@link nz.rd.determino.RecordedSchedules}), else by a search that stops at the first that does
     * ({@link Search#until}).
     */
    private static boolean gives(String test, Model model, int bound, String weak) {
        long t = System.nanoTime();
        boolean[] complete = {true};
        boolean found = nz.rd.determino.RecordedSchedules.gives(
                "litmus/" + test + "@" + model + "=" + weak.replace(' ', '_'),
                scenario(test, model),
                o -> o.label().equals(weak),
                bound(test, model, bound),
                () -> {
                    SearchResult r = search(test, model, bound).until(o -> o.label().equals(weak)).run();
                    assertLabels(test, model, r);
                    complete[0] = r.complete();
                    return r;
                });
        timing("allowed", test, model, nz.rd.determino.RecordedSchedules.lastHow, t);
        if (!found && !complete[0] && TestDepth.smoke()) {
            // An allowed outcome with no recorded schedule, not in a smoke search's first runs: unknown, so skipped,
            // not passed.
            Assumptions.abort(test + " under " + model + ": " + weak + " not found at smoke depth");
        }
        if (!found) {
            assertTrue(complete[0], test + " under " + model + " took more than 50,000 runs");
        }
        return found;
    }

    /** Per cell, how it was answered and how long it took: target/litmus-cells.tsv, for finding the slow ones. */
    private static void timing(String kind, String test, Model model, String how, long startNanos) {
        try {
            java.nio.file.Files.writeString(
                    java.nio.file.Path.of("target/litmus-cells.tsv"),
                    kind + "\t" + test + "\t" + model + "\t" + how + "\t" + (System.nanoTime() - startNanos) / 1_000_000
                            + "\n",
                    java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND);
        } catch (java.io.IOException e) {
            // Timings are a convenience.
        }
    }

    /** The search of a cell: {@code bound}, or the model's usual if -1, and at most 50,000 runs. */
    private static Search search(String test, Model model, int bound) {
        return scenario(test, model)
                .search()
                .bound(bound(test, model, bound))
                .reduction(Reduction.NEEDED_DEPARTURES)
                .maxRuns(TestDepth.maxRuns(50_000))
                // A run spends most of its time handing the baton between host threads, leaving the processors idle:
                // runs made at once fill them (twice as fast on four cores), with the same outcomes.
                .threads(Runtime.getRuntime().availableProcessors());
    }

    /** {@code bound}, or the model's usual if -1. */
    private static int bound(String test, Model model, int bound) {
        // IRIW has four threads; its weak outcome is two stale reads away, and a third departure only costs time. ARM's
        // weak outcomes are each at most two departures (a store placed early, a stale read), and its every store
        // offers placements: bound 2.
        bound = bound >= 0 ? bound : test.startsWith("IRIW") || model == Model.ARM64 || model == Model.ARM64_TYPICAL || model == Model.ARM64_BUFFERING || model == Model.JMM_BUFFERING
                || model == Model.ARM32 || model == Model.ARM32_BUFFERING || model == Model.ARM64_TYPICAL_BUFFERING || model == Model.ARM64_TYPICAL_NO_BUFFERING
                || model == Model.JMM_BUFFERING_PENDING || model == Model.ARM64_PENDING || model == Model.ARM64_BUFFERING_PENDING || model == Model.ARM32_PENDING
                || model == Model.ARM64_TYPICAL_PENDING || model == Model.POWER || model == Model.POWER_BUFFERING
                || model == Model.POWER_TYPICAL ? 2 : 3;
        return bound;
    }

    /** The cell's scenario: the test under the model. */
    private static Scenario scenario(String test, Model model) {
        // The models' own cells, under 2026-12-minimal: 2026-12-typical (the default) adds the compiler layer and load
        // buffering to every model, which the *_TYPICAL rows and the *_BUFFERING rows cover by name.
        // "ThreeThread.SB" names a method of another class of examples.litmus; a bare name, one of Litmus's.
        Class<?> examples = Litmus.class;
        String method = test;
        int dot = test.indexOf('.');
        if (dot > 0) {
            try {
                examples = Class.forName("examples.litmus." + test.substring(0, dot));
            } catch (ClassNotFoundException e) {
                throw new IllegalArgumentException(test, e);
            }
            method = test.substring(dot + 1);
        }
        Scenario s = Scenario.of(examples, method).edition(Edition.E2026_12_MINIMAL);
        s = switch (model) {
            case SEQUENTIAL -> s;
            case X86_64 -> s.memoryModel(MemoryModel.X86_64);
            case JMM -> s.memoryModel(MemoryModel.JMM);
            case JMM_DEPENDENCY_ORDERING -> s.memoryModel(MemoryModel.JMM).dependencyOrdering();
            case ARM64 -> s.memoryModel(MemoryModel.ARM64);
            case JMM_BUFFERING -> s.memoryModel(MemoryModel.JMM).loadBuffering();
            case ARM64_BUFFERING -> s.memoryModel(MemoryModel.ARM64).loadBuffering();
            case JMM_INCOHERENT -> s.memoryModel(MemoryModel.JMM).incoherentPlainReads();
            case X86_64_TYPICAL -> typical(s, MemoryModel.X86_64);
            case ARM64_TYPICAL -> typical(s, MemoryModel.ARM64);
            case SEQUENTIAL_TEARING -> s.wordTearing();
            case JMM_TEARING -> s.memoryModel(MemoryModel.JMM).wordTearing();
            case ARM32_TEARING -> s.memoryModel(MemoryModel.ARM32).wordTearing();
            case ARM32 -> s.memoryModel(MemoryModel.ARM32);
            case ARM32_BUFFERING -> s.memoryModel(MemoryModel.ARM32).loadBuffering();
            case ARM64_TYPICAL_BUFFERING -> typical(s, MemoryModel.ARM64).loadBuffering();
            case X86_64_TYPICAL_NO_BUFFERING -> typical(s, MemoryModel.X86_64).loadBuffering(false);
            case ARM64_TYPICAL_NO_BUFFERING -> typical(s, MemoryModel.ARM64).loadBuffering(false);
            case JMM_PENDING -> s.memoryModel(MemoryModel.JMM).pendingLoads();
            case JMM_DEPENDENCY_ORDERING_PENDING -> s.memoryModel(MemoryModel.JMM).dependencyOrdering().pendingLoads();
            case JMM_BUFFERING_PENDING -> s.memoryModel(MemoryModel.JMM).loadBuffering().pendingLoads();
            case ARM64_PENDING -> s.memoryModel(MemoryModel.ARM64).pendingLoads();
            case ARM64_BUFFERING_PENDING -> s.memoryModel(MemoryModel.ARM64).loadBuffering().pendingLoads();
            case ARM32_PENDING -> s.memoryModel(MemoryModel.ARM32).pendingLoads();
            case X86_64_TYPICAL_PENDING -> typical(s, MemoryModel.X86_64).pendingLoads();
            case ARM64_TYPICAL_PENDING -> typical(s, MemoryModel.ARM64).pendingLoads();
            case POWER -> s.memoryModel(MemoryModel.POWER);
            case POWER_BUFFERING -> s.memoryModel(MemoryModel.POWER).loadBuffering();
            case POWER_TYPICAL -> typical(s, MemoryModel.POWER);
        };
        return s;
    }

    /** As {@link #forbidden(String, String, Model...)}, within {@code bound} departures. */
    private static void forbiddenWithin(int bound, String test, String weak, Model... models) {
        for (Model m : models) {
            assertFalse(outcomes(test, m, bound).contains(weak), test + " should forbid " + weak + " under " + m + " within " + bound);
        }
    }

    /** Some run gives {@code weak}: the search stops at the first that does. */
    private static void allowed(String test, String weak, Model... models) {
        for (Model m : models) {
            assertTrue(gives(test, m, -1, weak), test + " should allow " + weak + " under " + m);
        }
    }

    /** As {@link #allowed(String, String, Model...)}, within {@code bound} departures. */
    private static void allowedWithin(int bound, String test, String weak, Model... models) {
        for (Model m : models) {
            assertTrue(gives(test, m, bound, weak), test + " should allow " + weak + " under " + m + " within " + bound);
        }
    }

    /** No run within the bound gives {@code weak}: a complete search. */
    private static void forbidden(String test, String weak, Model... models) {
        for (Model m : models) {
            long t = System.nanoTime();
            boolean seen = outcomes(test, m).contains(weak);
            timing("forbidden", test, m, "searched", t);
            assertFalse(seen, test + " should forbid " + weak + " under " + m);
        }
    }

    @Test
    void storeBuffering() {
        forbidden("SB", "0 0", Model.SEQUENTIAL);
        allowed("SB", "0 0", Model.X86_64, Model.JMM);
        forbidden("SB_volatile", "0 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM);
        // Release/acquire isn't SC: x86's plain movs and the JMM allow it, and ARM's LDAR after the DMB; STR of a setRelease.
        allowed("SB_releaseAcquire", "0 0", Model.X86_64, Model.JMM, Model.ARM64);
        forbidden("SB_releaseAcquire", "0 0", Model.SEQUENTIAL);
        // A volatile store, then an acquire load: only the JMM's letter allows it (x86 fences the store).
        allowed("SB_volatileStoreAcquireLoad", "0 0", Model.JMM);
        forbidden("SB_volatileStoreAcquireLoad", "0 0", Model.SEQUENTIAL, Model.X86_64, Model.ARM64);
        // The LMAX Disruptor's Sequence: a full fence between each store and load.
        forbidden("SB_sequenceFences", "0 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM, Model.ARM64);
    }

    /**
     * Seqlocks: a reader that sees new data between two equal even sequence reads ({@code 0 1 0}). Release stores and
     * acquire loads of the sequence aren't enough; Boehm's fences are (a release fence after the odd store, an acquire
     * fence before the second load), and the reader's fence is needed.
     */
    @Test
    void seqlocks() {
        allowed("SEQLOCK_releaseAcquire", "0 1 0", Model.JMM, Model.ARM64);
        forbidden("SEQLOCK_releaseAcquire", "0 1 0", Model.SEQUENTIAL, Model.X86_64);
        forbidden("SEQLOCK_fences", "0 1 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM, Model.ARM64);
        allowed("SEQLOCK_noReaderFence", "0 1 0", Model.JMM, Model.ARM64);
        forbidden("SEQLOCK_noReaderFence", "0 1 0", Model.SEQUENTIAL, Model.X86_64);
    }

    @Test
    void messagePassing() {
        forbidden("MP", "1 0", Model.SEQUENTIAL, Model.X86_64);
        allowed("MP", "1 0", Model.JMM);
        forbidden("MP_volatile", "1 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM);
        forbidden("MP_releaseAcquire", "1 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM); // VarHandle modes, modelled as called.
    }

    /**
     * Read-modify-writes in their own modes: atomic in every mode, acquiring and releasing only as the mode says
     * (VarHandle {@code *Plain}, {@code *Acquire}, {@code *Release}).
     */
    @Test
    void readModifyWriteModes() {
        forbidden("MP_releaseRmw", "1 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM, Model.ARM64);
        forbidden("MP_acquireRmw", "1 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM, Model.ARM64);
        forbidden("MP_releaseSequence", "2 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM, Model.ARM64);
        allowed("MP_plainRmw", "1 0", Model.JMM, Model.ARM64);       // A plain one releases nothing.
        forbidden("MP_plainRmw", "1 0", Model.SEQUENTIAL, Model.X86_64);      // A locked instruction on x86.
        allowed("MP_releaseRmwReader", "1 0", Model.JMM, Model.ARM64); // Its read acquires nothing.
        for (Model m : Model.values()) {
            if (m.compareTo(Model.ARM64) <= 0) {
                assertEquals(Set.of("1 0", "0 1"), outcomes("RMW_plainAtomic", m), "RMW_plainAtomic under " + m);
            }
        }
    }

    /**
     * A volatile read of a location written plainly: only volatile writes are in the synchronisation order, so it may
     * return an older write it isn't forced past (the JMM's letter; HotSpot shows it). A volatile write is never
     * passed over (MP_volatile, SB_volatile).
     */
    @Test
    void volatileReadersOfPlainWriters() {
        allowed("MP_volatileReader", "1 0", Model.JMM, Model.ARM64);
        forbidden("MP_volatileReader", "1 0", Model.SEQUENTIAL, Model.X86_64);
        allowed("MP_lockedWriterVolatileReader", "1 0", Model.JMM);
        // HotSpot on x86 shows it too (lock coarsening); TSO drains at monitor exit, ARM's acquire at the second
        // monitorenter orders the stores. A gap.
        forbidden("MP_lockedWriterVolatileReader", "1 0", Model.SEQUENTIAL, Model.X86_64, Model.ARM64);
    }

    @Test
    void fences() {
        forbidden("SB_fullFence", "0 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM);
        allowed("SB_releaseFence", "0 0", Model.X86_64, Model.JMM); // A release fence orders nothing before a later load.
        forbidden("MP_fences", "1 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM);
        forbidden("MP_storeStoreLoadLoad", "1 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM);
        allowed("MP_writerFenceOnly", "1 0", Model.JMM); // The reader's loads aren't ordered.
        forbidden("MP_writerFenceOnly", "1 0", Model.SEQUENTIAL, Model.X86_64);
    }

    /**
     * Full fences are sequentially consistent with each other and with volatile accesses (C++20's SC fences, the
     * VarHandle javadoc): with one on each reader, or against volatiles on the other side, the weak outcomes go.
     */
    @Test
    void fullFencesAreSequentiallyConsistent() {
        forbidden("IRIW_fences", "1 0 1 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM, Model.ARM64);
        forbidden("WRC_fences", "1 1 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM, Model.ARM64);
        forbidden("RWC_fences", "1 0 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM, Model.ARM64);
        forbidden("SB_volatileVsFence", "0 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM, Model.ARM64);
        // Release and acquire fences pass on releases, not what plain reads saw: the JMM's letter has no coherence
        // for plain reads through happens-before, so the last thread's read of x may be stale. ARM's release fence
        // is a full DMB ISH.
        allowed("WRC_releaseAcquireFences", "1 1 0", Model.JMM);
        forbidden("WRC_releaseAcquireFences", "1 1 0", Model.SEQUENTIAL, Model.X86_64, Model.ARM64);
    }

    @Test
    void threadConfinedCallsAreNoFences() {
        // A thread local's get and set, a thread's name: once each a step with a full fence, which hid both.
        forbidden("SB_threadLocal", "0 0", Model.SEQUENTIAL);
        allowed("SB_threadLocal", "0 0", Model.X86_64, Model.JMM);
        forbidden("MP_threadLocal", "1 0", Model.SEQUENTIAL, Model.X86_64);
        allowed("MP_threadLocal", "1 0", Model.JMM);
    }

    /** Only the outermost block's end is a barrier: a nested one's was, too, which hid these. */
    @Test
    void leavingANestedLockIsNoBarrier() {
        allowed("SB_nestedUnlock", "0 0", Model.X86_64, Model.JMM, Model.ARM64, Model.ARM32, Model.POWER);
        forbidden("SB_nestedUnlock", "0 0", Model.SEQUENTIAL);
        allowedWithin(3, "MP_nestedUnlock", "1 0", Model.JMM, Model.ARM64, Model.ARM32, Model.POWER);
        forbidden("MP_nestedUnlock", "1 0", Model.SEQUENTIAL, Model.X86_64);
    }

    /**
     * HotSpot's compiled code leaves a lock that a thread has waited on, or for, with a plain store: on x86, reads after the
     * block pass its stores. A machine shows it within a second; the same program with fresh locks never does.
     */
    @Test
    void leavingAnInflatedLockIsNoFenceOnX86() {
        allowed("SB_inflatedUnlock", "0 0", Model.X86_64, Model.JMM);
        forbidden("SB_inflatedUnlock", "0 0", Model.SEQUENTIAL);
        forbidden("SB_unlock", "0 0", Model.SEQUENTIAL, Model.X86_64);
        forbidden("MP_inflatedUnlock", "1 0", Model.SEQUENTIAL, Model.X86_64);
        // The lock itself is as good as ever: who enters next sees what the block stored.
        forbidden("INC_inflated", "1", Model.SEQUENTIAL, Model.X86_64, Model.JMM);
    }

    @Test
    void coherenceAndIriw() {
        forbidden("CoRR", "1 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM); // One thread's reads of a location don't go backwards.
        allowed("CoRR", "1 0", Model.JMM_INCOHERENT); // The letter: plain reads needn't be coherent.
        forbidden("CoRR_opaque", "1 0", Model.SEQUENTIAL, Model.X86_64, Model.JMM, Model.JMM_INCOHERENT, Model.ARM64); // Opaque ones are.
        forbidden("IRIW", "1 0 1 0", Model.SEQUENTIAL, Model.X86_64);
        allowed("IRIW", "1 0 1 0", Model.JMM);
        forbidden("IRIW_volatile", "1 0 1 0", Model.JMM);
        allowed("IRIW_acquire", "1 0 1 0", Model.JMM); // Release/acquire isn't multi-copy atomic by the letter.
        forbidden("IRIW_acquire", "1 0 1 0", Model.SEQUENTIAL, Model.X86_64);
        // Through two references to one object. HotSpot shows it (C2 reorders loads it can't prove alias, jcstress
        // BasicJMM_05_Coherence.SameRead), so any JVM may: under the JMM a plain read is coherent only with reads
        // through the same reference path since the last compiler barrier (until 2026-12 it was forbidden here).
        forbidden("CoRR_alias", "1 0", Model.SEQUENTIAL, Model.X86_64, Model.ARM64, Model.ARM32);
        allowed("CoRR_alias", "1 0", Model.JMM, Model.JMM_DEPENDENCY_ORDERING, Model.JMM_INCOHERENT);
        forbidden("CoRR_aliasFenced", "1 0", Model.JMM, Model.JMM_DEPENDENCY_ORDERING, Model.X86_64_TYPICAL, Model.ARM64_TYPICAL);
    }

    /**
     * 2+2W ({@code x = 1; y = 2 || y = 1; x = 2}, final {@code 1 1}): each location's coherence order differs from the
     * order its stores ran in. The JMM and ARM allow it with plain stores; ARM's {@code STLR} orders each second store
     * after the first, and the JMM's release stores don't (nothing is read, so nothing synchronises); volatile
     * stores are sequentially consistent. SC and x86's TSO keep coherence in store order.
     */
    @Test
    void twoPlusTwoWrites() {
        forbidden("TwoPlusTwoW", "1 1", Model.SEQUENTIAL, Model.X86_64);
        allowed("TwoPlusTwoW", "1 1", Model.JMM, Model.JMM_DEPENDENCY_ORDERING, Model.ARM64, Model.ARM64_TYPICAL);
        forbidden("TwoPlusTwoW_release", "1 1", Model.SEQUENTIAL, Model.X86_64, Model.X86_64_TYPICAL, Model.ARM64, Model.ARM64_TYPICAL);
        allowed("TwoPlusTwoW_release", "1 1", Model.JMM);
        forbidden("TwoPlusTwoW_volatile", "1 1", Model.SEQUENTIAL, Model.X86_64, Model.X86_64_TYPICAL, Model.JMM, Model.ARM64, Model.ARM64_TYPICAL);
    }

    /**
     * Word tearing (JLS 17.7), with {@code wordTearing()}: a 32-bit JVM's plain {@code long} and {@code double} are two
     * halves, so a read may see a write half done, or halves of two writes. 64-bit HotSpot, every model without the
     * option, never tears; volatile and opaque accesses never do.
     */
    @Test
    void wordTearing() {
        for (String torn : new String[] {"-4294967296", "4294967295"}) {
            forbidden("Tear_plainLong", torn, Model.SEQUENTIAL, Model.X86_64, Model.JMM, Model.ARM64);
            allowed("Tear_plainLong", torn, Model.SEQUENTIAL_TEARING, Model.JMM_TEARING, Model.ARM32_TEARING);
            allowed("Tear_arrayElement", torn, Model.SEQUENTIAL_TEARING, Model.JMM_TEARING, Model.ARM32_TEARING);
            allowed("Tear_double", torn, Model.SEQUENTIAL_TEARING, Model.JMM_TEARING);
            forbidden("Tear_volatileLong", torn, Model.SEQUENTIAL_TEARING, Model.JMM_TEARING, Model.ARM32_TEARING);
            forbidden("Tear_opaqueLong", torn, Model.SEQUENTIAL_TEARING, Model.JMM_TEARING, Model.ARM32_TEARING);
        }
        for (String combined : new String[] {"4294967298", "8589934593"}) {
            forbidden("Tear_twoWriters", combined, Model.SEQUENTIAL, Model.JMM, Model.ARM64);
            allowed("Tear_twoWriters", combined, Model.SEQUENTIAL_TEARING, Model.JMM_TEARING, Model.ARM32_TEARING);
        }
        assertThrows(IllegalArgumentException.class, () -> Scenario.of(Litmus.class, "Tear_plainLong").memoryModel(MemoryModel.X86_64).wordTearing()
                .explore(1, Reduction.NEEDED_DEPARTURES, 10));
    }

    @Test
    void dependencyOrdering() {
        // A reference published by a release store, read plainly, then read through.
        allowed("MP_releaseDependency", "1 0", Model.JMM);                 // The letter: the dependent read may be stale.
        forbidden("MP_releaseDependency", "1 0", Model.JMM_DEPENDENCY_ORDERING);  // What every JVM gives.
        // Published by a plain store: unsafe either way.
        allowed("MP_plainDependency", "1 0", Model.JMM, Model.JMM_DEPENDENCY_ORDERING);
        // Read through a reference loaded earlier, while the same object also arrives by a release: still stale.
        // Per object this is wrongly forbidden; it takes knowing which load produced the receiver.
        allowed("MP_otherReference", "1 0", Model.JMM_DEPENDENCY_ORDERING);
        // The same across calls: dependencies cross a call by its arguments (each parameter carries exactly the loads
        // its argument came from), and a lambda (a JDK interface call) falls back to every load that gave the object.
        allowed("MP_otherReferenceCall", "1 0", Model.JMM, Model.JMM_DEPENDENCY_ORDERING, Model.ARM64);
        allowed("MP_releaseDependencyCall", "1 0", Model.JMM);
        forbidden("MP_releaseDependencyCall", "1 0", Model.JMM_DEPENDENCY_ORDERING, Model.ARM64);
        allowed("MP_releaseDependencyLambda", "1 0", Model.JMM);
        forbidden("MP_releaseDependencyLambda", "1 0", Model.JMM_DEPENDENCY_ORDERING, Model.ARM64);
        // Passed on: a thread reads the reference plainly and writes it elsewhere (its write depends on its read by data),
        // and a read through it by way of that write sees what the first write released. The write carries what the
        // writer's loads of the reference saw, to a third thread or to the same thread reading its own write back
        // (ConcurrentSkipListMap's unlinkNode, then doPut: it lost an insert, reading a live node's value as null).
        allowed("WRC_releaseDependency", "1 0", Model.JMM);
        forbidden("WRC_releaseDependency", "1 0", Model.JMM_DEPENDENCY_ORDERING, Model.ARM64);
        allowed("MP_releaseDependencyPassedOn", "1 0", Model.JMM);
        forbidden("MP_releaseDependencyPassedOn", "1 0", Model.JMM_DEPENDENCY_ORDERING, Model.ARM64);
    }

    /**
     * Two promises can't justify each other: with both of LB_data's or LB_control's reads promised, neither write derives
     * from the promise it keeps, but each comes after the other's. That is four departures deep, past the usual bound for
     * these models: the JMM's gave 1 1 and 2 2, and ARM32's and POWER's too (at three).
     */
    @Test
    void promisesDoNotJustifyEachOther() {
        for (String thinAir : new String[] {"1 1", "2 2"}) {
            forbiddenWithin(5, "LB_data", thinAir, Model.JMM_BUFFERING, Model.ARM32_BUFFERING, Model.POWER_BUFFERING);
        }
        forbiddenWithin(5, "LB_control", "1 1", Model.JMM_BUFFERING, Model.ARM32_BUFFERING, Model.POWER_BUFFERING);
        forbiddenWithin(4, "ThreeThread.LB_data", "1 1 1", Model.JMM_BUFFERING);
        allowed("LB", "1 1", Model.ARM32_BUFFERING, Model.POWER_BUFFERING); // What isn't circular stays.
    }

    /**
     * Load buffering across fences, release stores and dependencies ({@code LoadBuffering}): 1 1 goes where every thread
     * keeps its load before its store, whichever way each does, and stays where one doesn't.
     */
    @Test
    void loadBufferingAcrossFences() {
        Model[] all = {Model.JMM_BUFFERING, Model.ARM64_BUFFERING, Model.ARM32_BUFFERING, Model.POWER_BUFFERING};
        for (String t : new String[] {"releaseFences", "releaseStores", "releaseFenceReleaseStore", "releaseFenceAcquireFence",
            "dataAcquireFence", "dataReleaseFence", "dataReleaseStore"}) {
            forbiddenWithin(3, "LoadBuffering." + t, "1 1", all);
        }
        for (String t : new String[] {"oneAcquireFence", "oneReleaseFence", "oneReleaseStore"}) {
            allowed("LoadBuffering." + t, "1 1", all);
        }
        // The fenced side's store is no constant, so its read can't be promised: the other's must be, across the fence.
        allowed("LoadBuffering.oneAcquireFenceComputed", "1 6", all);
        // A volatile store holds back no later store under the JMM or ARM64; ARMv7's DMB and POWER's lwsync before it do.
        allowed("LoadBuffering.releaseStoreBetween", "1 1", Model.JMM_BUFFERING, Model.ARM64_BUFFERING);
        forbiddenWithin(3, "LoadBuffering.releaseStoreBetween", "1 1", Model.ARM32_BUFFERING, Model.POWER_BUFFERING);
    }

    /**
     * A thread that has read a write ahead of time doesn't read behind it after: not by a volatile read (found by
     * {@code GeneratedLitmusTest}: the JMM's gave 1 0) nor by a read-modify-write; and one that acquires it gets what it
     * releases.
     */
    @Test
    void readsAfterAPromiseStayAheadOfIt() {
        Model[] all = {Model.JMM_BUFFERING, Model.ARM64_BUFFERING, Model.ARM32_BUFFERING, Model.POWER_BUFFERING};
        forbiddenWithin(3, "Coherence.readThenVolatileRead", "1 0", all);
        forbiddenWithin(3, "Coherence.readThenGetAndAdd", "1 0", all);
        forbiddenWithin(3, "Coherence.readThenAcquire", "1 0", all);
        forbiddenWithin(3, "Coherence.readThenOverwrite", "2 2", all); // Its own write goes after what it read.
        for (Model m : new Model[] {Model.JMM_BUFFERING, Model.ARM64_BUFFERING, Model.ARM32_BUFFERING, Model.POWER_BUFFERING,
                Model.ARM64_TYPICAL}) {
            forbidden("Coherence.readThenFailedExchange", "1 0", m);
        }
    }

    /**
     * With the compiler's reorderings too (the typical edition), one location stays coherent for each thread. Found by
     * {@code GeneratedLitmusTest}: x86-64's typical edition left y at 1, and ARM64's read x backwards.
     */
    @Test
    void scheduledLoadsKeepEachLocationCoherent() {
        forbidden("Coherence.storesAfterLateLoad", "1 1", Model.X86_64_TYPICAL, Model.ARM64_TYPICAL);
        forbidden("Coherence.readTwice", "1 0", Model.X86_64_TYPICAL, Model.ARM64_TYPICAL);
        forbidden("Coherence.failedExchangeThenRead", "1 0", Model.X86_64_TYPICAL, Model.ARM64_TYPICAL);
    }

    /**
     * A store placed before one already made (2+2W) gives that one's thread something its later fenced stores go after.
     * ARM32 and POWER had 2 1 with T2's y going before T1's, three departures deep ({@code GeneratedLitmusTest}).
     */
    @Test
    void fencedStoresFollowWhatIsPlacedBeforeThem() {
        forbiddenWithin(4, "Coherence.twoPlusTwoWFenced", "2 1", Model.ARM32, Model.POWER);
        forbiddenWithin(3, "Coherence.twoPlusTwoWFenced", "2 1", Model.ARM64);
        allowed("Coherence.twoPlusTwoWFenced", "2 1", Model.JMM); // Its letter orders no two locations' writes without a read.
        // The same with x = 2 read ahead of time: it takes the read's place, after what is before that.
        forbiddenWithin(3, "Coherence.twoPlusTwoWFencedRead", "2 2 1", Model.ARM32_BUFFERING, Model.POWER_BUFFERING);
    }

    /**
     * A gap, pinned: only a plain or opaque store makes a write that was read ahead of time, so load buffering out of a
     * release or volatile store isn't found, though the JMM and ARM allow it. Rare in real code: the reading side must
     * mix a plain load with it. ({@code GeneratedLitmusTest} with {@code -Dlitmus.missing=true} shows it.)
     */
    @Test
    void loadBufferingFromAReleaseStoreIsNotFound() {
        forbidden("LoadBuffering.fromReleaseStore", "1 1", Model.JMM_BUFFERING, Model.ARM64_BUFFERING);
    }

    /**
     * A gap, pinned, but not under the JMM: a read-modify-write returns the last store made, never an older one as a plain
     * read may. It goes before a store by running before it, unless its thread has seen something the store's thread did
     * after: then only if that read was satisfied ahead of time, as a plain one may be and an acquiring one isn't. The JMM
     * has it come before a store already made.
     */
    @Test
    void aSwapGoesBeforeAnotherThreadsStoreOnlyByRunningFirst() {
        Model[] all = {Model.JMM_BUFFERING, Model.ARM64_BUFFERING, Model.ARM32_BUFFERING, Model.POWER_BUFFERING};
        allowed("Coherence.swapBeforeAnEarlierStore", "2 0", all);
        allowed("Coherence.acquireThenSwapBeforeAnEarlierStore", "2 0", Model.JMM_BUFFERING);
        forbidden("Coherence.acquireThenSwapBeforeAnEarlierStore", "2 0", Model.ARM64_BUFFERING, Model.ARM32_BUFFERING, Model.POWER_BUFFERING);
    }

    /** What a thread read passes on through a volatile or a monitor: the store after it comes after that read. */
    @Test
    void loadBufferingAcrossThreads() {
        forbiddenWithin(4, "LoadBuffering.volatileThenFence", "1 1 1", Model.JMM_BUFFERING);
        forbiddenWithin(4, "LoadBuffering.monitorThenFence", "1 1 1", Model.JMM_BUFFERING);
        forbidden("LoadBuffering.volatileThenFence", "1 1 1", Model.ARM64_BUFFERING, Model.ARM32_BUFFERING, Model.POWER_BUFFERING);
    }

    /**
     * Load buffering: a read sees a write that comes after it. One departure (the read is promised its value); the
     * other thread's read of the first's write is the usual one. Not where each write depends on its thread's read:
     * that would be a value out of thin air.
     */
    @Test
    void loadBuffering() {
        forbidden("LB", "1 1", Model.SEQUENTIAL, Model.X86_64, Model.JMM, Model.ARM64); // Without promises, nothing reads ahead.
        allowed("LB", "1 1", Model.JMM_BUFFERING, Model.ARM64_BUFFERING, Model.ARM64_TYPICAL_BUFFERING);
        // C2 schedules a plain load after later stores that don't depend on it, on any CPU (LB's 1 1 on
        // HotSpot 21, x86_64, with either actor compiled by C2): the presets have load buffering on, unless turned off.
        allowed("LB", "1 1", Model.X86_64_TYPICAL, Model.ARM64_TYPICAL);
        forbidden("LB", "1 1", Model.X86_64_TYPICAL_NO_BUFFERING, Model.ARM64_TYPICAL_NO_BUFFERING);
        forbidden("LB_control", "1 1", Model.X86_64_TYPICAL, Model.ARM64_TYPICAL);
        forbidden("LB_data", "1 1", Model.X86_64_TYPICAL, Model.ARM64_TYPICAL);
        forbidden("SB_volatile", "0 0", Model.X86_64_TYPICAL);
        forbidden("MP_volatile", "1 0", Model.X86_64_TYPICAL);
        forbidden("CoRR", "1 0", Model.X86_64_TYPICAL);
        forbidden("CoWR", "2 1", Model.X86_64_TYPICAL, Model.ARM64_TYPICAL);
        allowed("LB_bothAfterRead", "0 1 0 1", Model.JMM_BUFFERING, Model.ARM64_BUFFERING);
        forbidden("LB_control", "1 1", Model.SEQUENTIAL, Model.X86_64, Model.JMM_BUFFERING, Model.ARM64_BUFFERING);
        forbidden("LB_data", "1 1", Model.SEQUENTIAL, Model.X86_64, Model.JMM_BUFFERING, Model.ARM64_BUFFERING, Model.ARM64_TYPICAL_BUFFERING);
        // An acquire fence between the load and the store keeps the load before it, so no promise passes it (seen
        // running jcstress's StampedLockPairwiseTests.tOR_V.orWL_V: under the JMM with load buffering an optimistic
        // read was promised the writer's value and still validated). A volatile read between doesn't: an acquire
        // orders what follows it, not what precedes it, which is why StampedLock.validate needs the fence.
        forbidden("LB_acquireFenced", "1 1", Model.SEQUENTIAL, Model.X86_64, Model.JMM_BUFFERING, Model.ARM64_BUFFERING,
                Model.X86_64_TYPICAL, Model.ARM64_TYPICAL, Model.POWER_BUFFERING);
        allowed("LB_volatileReadBetween", "1 1", Model.JMM_BUFFERING, Model.ARM64_BUFFERING);
        forbidden("LB_volatileReadBetween", "1 1", Model.SEQUENTIAL, Model.X86_64, Model.X86_64_TYPICAL);
        // What promises must not let through: the cells that forbid an outcome still do.
        forbidden("SB_volatile", "0 0", Model.JMM_BUFFERING, Model.ARM64_BUFFERING);
        forbidden("MP_volatile", "1 0", Model.JMM_BUFFERING, Model.ARM64_BUFFERING);
        forbidden("CoRR", "1 0", Model.JMM_BUFFERING, Model.ARM64_BUFFERING);
        // A promised read never takes a thread past its own write (a StampedLock would throw from correct code).
        forbidden("CoWR", "2 1", Model.SEQUENTIAL, Model.X86_64, Model.JMM, Model.ARM64, Model.JMM_BUFFERING, Model.ARM64_BUFFERING);
        forbidden("WRC_data", "1 1 0", Model.ARM64_BUFFERING);
        forbidden("WRC_control", "1 1 0", Model.ARM64_BUFFERING);
    }

    /**
     * Load buffering of values that aren't a single constant: computed from constants in locals ({@code v++}), which the
     * rewriter folds; and from a read of another location, which nothing promises (a gap: it would take running the
     * writing thread ahead to learn what it will write).
     */
    @Test
    void loadBufferingOfComputedValues() {
        allowed("LB_folded", "1 1", Model.JMM_BUFFERING, Model.ARM64_BUFFERING, Model.ARM32_BUFFERING, Model.ARM64_TYPICAL_BUFFERING);
        allowed("LB_folded", "1 1", Model.X86_64_TYPICAL);
        forbidden("LB_folded", "1 1", Model.SEQUENTIAL, Model.X86_64, Model.X86_64_TYPICAL_NO_BUFFERING, Model.JMM, Model.ARM64);
        forbidden("LB_computed", "1 1", Model.X86_64_TYPICAL); // The same gap.
        forbidden("LB_computed", "1 1", Model.SEQUENTIAL, Model.X86_64, Model.JMM_BUFFERING, Model.ARM64_BUFFERING); // The gap.
        // A promise kept by a write after a release fence, read before an acquire fence: the fences synchronise, so
        // what the reader did after its fence comes after the writer's writes before its fence.
        forbidden("Co_deepFenced", "1 1", Model.SEQUENTIAL, Model.X86_64, Model.X86_64_TYPICAL, Model.JMM, Model.JMM_DEPENDENCY_ORDERING, Model.ARM64, Model.ARM64_TYPICAL,
                Model.ARM32, Model.JMM_BUFFERING, Model.ARM64_BUFFERING, Model.ARM32_BUFFERING);
    }

    /**
     * Pending loads ({@code pendingLoads()}): a load kept in a local
     * may be read at the local's first use, after the thread's later stores. That reaches LB of computed values where
     * the read's value stays in a local ({@code LB_computedLocal}), with no value guessed, and nothing else: the
     * thin-air rows stay forbidden (every read takes a value some thread wrote), and the rows with no load kept past a
     * store are as they were.
     */
    @Test
    void pendingLoads() {
        allowed("LB_computedLocal", "1 1", Model.JMM_PENDING, Model.JMM_DEPENDENCY_ORDERING_PENDING, Model.ARM64_PENDING, Model.ARM32_PENDING,
                Model.X86_64_TYPICAL_PENDING, Model.ARM64_TYPICAL_PENDING, Model.JMM_BUFFERING_PENDING, Model.ARM64_BUFFERING_PENDING);
        forbidden("LB_computedLocal", "1 1", Model.SEQUENTIAL, Model.X86_64, Model.JMM, Model.ARM64, Model.JMM_BUFFERING, Model.ARM64_BUFFERING,
                Model.X86_64_TYPICAL, Model.ARM64_TYPICAL);
        // The store of the value read is its use: nothing comes between, so the gap stays (promises' job).
        forbidden("LB_computed", "1 1", Model.JMM_PENDING, Model.ARM64_PENDING);
        // Thin air: a pending load is read before the write that depends on it.
        for (String thinAir : new String[] {"LB_data", "LB_control", "LB_dataPending", "LB_controlPending"}) {
            forbidden(thinAir, "1 1", Model.JMM_PENDING, Model.JMM_DEPENDENCY_ORDERING_PENDING, Model.ARM64_PENDING, Model.ARM32_PENDING,
                    Model.X86_64_TYPICAL_PENDING, Model.ARM64_TYPICAL_PENDING, Model.JMM_BUFFERING_PENDING, Model.ARM64_BUFFERING_PENDING);
        }
        // A pending load is read later than issued, never earlier: after an acquire it is still after it.
        forbidden("MP_volatilePending", "1 0", Model.JMM_PENDING, Model.ARM64_PENDING, Model.X86_64_TYPICAL_PENDING, Model.ARM64_TYPICAL_PENDING);
        // As they were, outcome for outcome: MP, SB, LB and the dependency rows.
        String[][] same = {{"MP", "JMM"}, {"SB", "JMM"}, {"LB", "ARM64"}, {"MP", "X86_64_TYPICAL"}, {"SB", "ARM64_TYPICAL"},
                {"MP_releaseDependency", "JMM_DEPENDENCY_ORDERING"}, {"MP_releaseDependency", "JMM"}, {"WRC_releaseDependency", "ARM64"},
                {"MP_releaseDependencyPassedOn", "JMM_DEPENDENCY_ORDERING"}, {"LB", "JMM_BUFFERING"}};
        for (String[] row : same) {
            Model off = Model.valueOf(row[1]);
            Model on = Model.valueOf(row[1].equals("JMM_BUFFERING") ? "JMM_BUFFERING_PENDING" : row[1] + "_PENDING");
            assertEquals(outcomes(row[0], off), outcomes(row[0], on), row[0] + " under " + off + ", with pending loads and without");
        }
    }

    /**
     * Coherence order far from execution order: T2's write is placed before three writes made before it ran, which
     * T2 hasn't seen and doesn't happen after (the JMM), or which its write isn't ordered after (ARM: its load and
     * store are independent; the release fence orders T1's stores, not T2's).
     */
    @Test
    void coherenceFarFromExecutionOrder() {
        allowed("Co_deep", "1 1", Model.JMM, Model.JMM_DEPENDENCY_ORDERING, Model.ARM64, Model.ARM64_TYPICAL, Model.ARM32);
        forbidden("Co_deep", "1 1", Model.SEQUENTIAL, Model.X86_64, Model.X86_64_TYPICAL);
        allowed("Co_deepReleaseOnly", "1 1", Model.JMM, Model.ARM64, Model.ARM64_TYPICAL);
        forbidden("Co_deepReleaseOnly", "1 1", Model.SEQUENTIAL, Model.X86_64, Model.X86_64_TYPICAL);
    }

    /**
     * A plain write after a volatile one (roach motel): it may move up into the volatile's region, so it may be seen,
     * and be in coherence order, before the volatile write. The JMM allows both; so does ARM ({@code STLR} doesn't
     * order a later {@code STR}). x86 doesn't (the volatile store's {@code LOCK}ed fence, a compiler barrier too). But MP's
     * reader, a plain read and then a volatile one, C2 compiles the other way round ({@code VolatileLoadEarlyTest}).
     */
    @Test
    void plainWriteAfterAVolatileWrite() {
        allowed("TwoPlusTwoW_volatileFirst", "1 1", Model.JMM, Model.JMM_DEPENDENCY_ORDERING, Model.ARM64, Model.ARM64_TYPICAL);
        forbidden("TwoPlusTwoW_volatileFirst", "1 1", Model.SEQUENTIAL, Model.X86_64, Model.X86_64_TYPICAL, Model.ARM32);
        allowed("MP_volatileFirst", "1 0", Model.ARM64, Model.ARM64_TYPICAL, Model.ARM32, Model.JMM_BUFFERING, Model.X86_64_TYPICAL);
        forbidden("MP_volatileFirst", "1 0", Model.SEQUENTIAL, Model.X86_64);
    }

    /**
     * 32-bit ARM (ARMv7), as HotSpot compiles for it: what {@link #arm} allows, and, not being multi-copy atomic, a
     * write seen by a middle thread need not have reached a third (WRC with a data dependency and a barrier in the
     * reader); barriers ({@code DMB}, every fence and every volatile, acquire and release access) are cumulative and
     * sequentially consistent with each other.
     */
    @Test
    void arm32() {
        allowed("SB", "0 0", Model.ARM32);
        // DMB; STR then LDR; DMB: nothing orders the store before the load. Three departures here: a load and the DMB
        // after it are one step, so each thread's read goes stale and the threads interleave.
        allowedWithin(3, "SB_releaseAcquire", "0 0", Model.ARM32);
        forbidden("SB_volatile", "0 0", Model.ARM32);
        forbidden("SB_fullFence", "0 0", Model.ARM32);
        forbidden("SB_releaseFence", "0 0", Model.ARM32);
        forbidden("SB_volatileVsFence", "0 0", Model.ARM32);
        allowed("MP", "1 0", Model.ARM32);
        allowed("MP_writerFenceOnly", "1 0", Model.ARM32);
        allowed("MP_plainDependency", "1 0", Model.ARM32);
        allowed("MP_volatileReader", "1 0", Model.ARM32);
        forbidden("MP_volatile", "1 0", Model.ARM32);
        forbidden("MP_releaseAcquire", "1 0", Model.ARM32);
        forbidden("MP_fences", "1 0", Model.ARM32);
        forbidden("MP_storeStoreLoadLoad", "1 0", Model.ARM32);
        forbidden("MP_releaseDependency", "1 0", Model.ARM32);
        forbidden("MP_releaseRmw", "1 0", Model.ARM32);
        forbidden("MP_acquireRmw", "1 0", Model.ARM32);
        allowed("MP_plainRmw", "1 0", Model.ARM32);
        forbidden("CoRR", "1 0", Model.ARM32);
        forbidden("CoRR_opaque", "1 0", Model.ARM32);
        forbidden("CoWR", "2 1", Model.ARM32, Model.ARM32_BUFFERING);
        allowed("IRIW", "1 0 1 0", Model.ARM32);
        forbidden("IRIW_volatile", "1 0 1 0", Model.ARM32);
        forbidden("IRIW_acquire", "1 0 1 0", Model.ARM32); // LDR; DMB: the DMBs are sequentially consistent.
        forbidden("IRIW_fences", "1 0 1 0", Model.ARM32);
        allowed("WRC", "1 1 0", Model.ARM32);
        allowed("WRC_independent", "1 1 0", Model.ARM32);
        // Not multi-copy atomic: the middle thread's dependency orders its write after its read, but what it read
        // needn't have reached the last thread. ARM (multi-copy atomic) forbids these.
        allowed("WRC_data", "1 1 0", Model.ARM32);
        allowed("WRC_control", "1 1 0", Model.ARM32);
        forbidden("WRC_data", "1 1 0", Model.ARM64);
        forbidden("WRC_fences", "1 1 0", Model.ARM32);
        forbidden("WRC_releaseAcquireFences", "1 1 0", Model.ARM32);
        forbidden("RWC_fences", "1 0 0", Model.ARM32);
        // ISA2: the first thread's barrier is cumulative through the second's data dependency.
        forbidden("ISA2_data", "1 1 0", Model.ARM32, Model.ARM64);
        // T2's write may go first, before its read is satisfied: under ARM32 that takes load buffering (its writes keep
        // their place in coherence order, not in one memory order as ARM's do).
        allowed("ISA2_po", "1 1 0", Model.ARM32_BUFFERING, Model.ARM64);
        allowed("ISA2_data", "1 1 0", Model.JMM);
        allowed("TwoPlusTwoW", "1 1", Model.ARM32);
        forbidden("TwoPlusTwoW_release", "1 1", Model.ARM32);
        forbidden("TwoPlusTwoW_volatile", "1 1", Model.ARM32);
        allowed("R", "2 0", Model.ARM32, Model.ARM64, Model.JMM, Model.X86_64);
        forbidden("R", "2 0", Model.SEQUENTIAL);
        forbidden("R_fences", "2 0", Model.ARM32, Model.ARM64, Model.JMM, Model.X86_64, Model.SEQUENTIAL);
        allowed("S", "2 1", Model.ARM32, Model.ARM64, Model.JMM);
        forbidden("S", "2 1", Model.SEQUENTIAL, Model.X86_64);
        forbidden("S_fenceData", "2 1", Model.ARM32, Model.ARM64, Model.ARM32_BUFFERING, Model.ARM64_BUFFERING);
        forbidden("LB", "1 1", Model.ARM32);
        allowed("LB", "1 1", Model.ARM32_BUFFERING);
        forbidden("LB_control", "1 1", Model.ARM32_BUFFERING);
        forbidden("LB_data", "1 1", Model.ARM32_BUFFERING);
        forbidden("SB_volatile", "0 0", Model.ARM32_BUFFERING);
        forbidden("MP_volatile", "1 0", Model.ARM32_BUFFERING);
    }

    /** HotSpot on AArch64: the table's ARM column. */
    @Test
    void arm() {
        allowed("SB", "0 0", Model.ARM64);
        forbidden("SB_volatile", "0 0", Model.ARM64);
        forbidden("SB_fullFence", "0 0", Model.ARM64);
        forbidden("SB_releaseFence", "0 0", Model.ARM64); // DMB ISH, which is a full barrier.
        allowed("MP", "1 0", Model.ARM64);
        forbidden("MP_volatile", "1 0", Model.ARM64);
        forbidden("MP_releaseAcquire", "1 0", Model.ARM64);
        forbidden("MP_fences", "1 0", Model.ARM64);
        forbidden("MP_storeStoreLoadLoad", "1 0", Model.ARM64);
        allowed("MP_writerFenceOnly", "1 0", Model.ARM64);
        forbidden("MP_releaseDependency", "1 0", Model.ARM64); // The address dependency orders the read.
        allowed("MP_plainDependency", "1 0", Model.ARM64);
        allowed("MP_otherReference", "1 0", Model.ARM64);
        forbidden("CoRR", "1 0", Model.ARM64);
        allowed("WRC", "1 1 0", Model.ARM64);
        forbidden("WRC_data", "1 1 0", Model.ARM64);
        forbidden("WRC_control", "1 1 0", Model.ARM64);
        // The middle thread's write doesn't depend on its read, so it may be visible before what that read saw.
        allowed("WRC_independent", "1 1 0", Model.ARM64);
    }

    /**
     * HotSpot on x86: what C2 does to plain stores on top of the CPU's TSO. Plain TSO, the CPU alone,
     * forbids message passing's {@code 1 0} and the partly built object that jcstress records on x86_64
     * ({@code BasicJMM_06_Causality.PlainReads}, {@code BasicJMM_08_Finals.PlainInit}).
     */
    @Test
    void hotspotOnX86() {
        forbidden("MP", "1 0", Model.X86_64);
        forbidden("MP_plainInit", "1 0", Model.SEQUENTIAL, Model.X86_64);
        allowed("MP_plainInit", "1 0", Model.JMM, Model.ARM64);
        // The compiler schedules the second plain store first.
        allowed("MP", "1 0", Model.X86_64_TYPICAL);
        allowed("MP_plainInit", "1 0", Model.X86_64_TYPICAL);
        allowed("MP_plainDependency", "1 0", Model.X86_64_TYPICAL);
        allowed("MP_volatileReader", "1 0", Model.X86_64_TYPICAL);
        allowed("SB", "0 0", Model.X86_64_TYPICAL);
        // Never across a compiler barrier: a volatile or release store, a fence, a read-modify-write, a final's freeze.
        forbidden("MP_volatile", "1 0", Model.X86_64_TYPICAL);
        forbidden("MP_releaseAcquire", "1 0", Model.X86_64_TYPICAL);
        forbidden("MP_fences", "1 0", Model.X86_64_TYPICAL);
        forbidden("MP_storeStoreLoadLoad", "1 0", Model.X86_64_TYPICAL);
        forbidden("MP_releaseDependency", "1 0", Model.X86_64_TYPICAL);
        forbidden("MP_releaseRmw", "1 0", Model.X86_64_TYPICAL);
        forbidden("MP_plainRmw", "1 0", Model.X86_64_TYPICAL);
        forbidden("SB_volatile", "0 0", Model.X86_64_TYPICAL);
        forbidden("SB_fullFence", "0 0", Model.X86_64_TYPICAL);
        // One location's stores stay in order, and a thread reads its own.
        forbidden("CoRR", "1 0", Model.X86_64_TYPICAL);
        forbidden("CoWR", "2 1", Model.X86_64_TYPICAL);
        // Two writers' stores each scheduled first: 2+2W (twoPlusTwoWrites).
        allowed("TwoPlusTwoW", "1 1", Model.X86_64_TYPICAL);
        // C2 schedules a plain load anywhere back to the last compiler barrier: a fence on the writer alone isn't
        // enough (BasicJMM_06), nor is TSO's multi-copy atomicity for plain readers (IRIW).
        allowed("MP_writerFenceOnly", "1 0", Model.X86_64_TYPICAL);
        allowed("IRIW", "1 0 1 0", Model.X86_64_TYPICAL);
        forbidden("IRIW_volatile", "1 0 1 0", Model.X86_64_TYPICAL);
        forbidden("IRIW_fences", "1 0 1 0", Model.X86_64_TYPICAL);
        // Two loads of one field through references it can't tell are the same are two loads, in either order
        // (BasicJMM_05.SameRead); through the same reference they are one.
        allowed("CoRR_alias", "1 0", Model.X86_64_TYPICAL);
        // Locks on objects that never escape are elided (AdvancedJMM_14), adjacent blocks on one monitor coarsened
        // (AdvancedJMM_01); a lock both threads take, or mutual exclusion, still orders.
        allowed("MP_unsharedLocks", "1 0", Model.X86_64_TYPICAL);
        forbidden("MP_unsharedLocks", "1 0", Model.X86_64);
        // MP_lockedWriterVolatileReader's coarsened 1 0 is four departures deep: CompilerTest finds it.
        forbidden("MP_sharedLock", "1 0", Model.SEQUENTIAL, Model.X86_64, Model.X86_64_TYPICAL, Model.JMM, Model.ARM64, Model.ARM64_TYPICAL);
        forbidden("MP_lockedBoth", "1 0", Model.SEQUENTIAL, Model.X86_64, Model.X86_64_TYPICAL, Model.JMM, Model.ARM64, Model.ARM64_TYPICAL);
        allowed("MP_unsharedLocks", "1 0", Model.JMM, Model.ARM64); // Nobody else takes the locks: no edge.
    }

    /**
     * Escape analysis beyond {@code new Object()}: C2 elides locks on any object or array it sees all
     * of, its constructor inlined (jcstress {@code AdvancedJMM_14} with a program class or an array: {@code 1 0} on
     * x86_64 with the reader compiled). An object whose constructor lets it go keeps its lock.
     */
    @Test
    void escapeAnalysisBeyondObject() {
        for (String test : new String[] {"MP_unsharedLocksProgramClass", "MP_unsharedLocksArray"}) {
            allowed(test, "1 0", Model.X86_64_TYPICAL, Model.ARM64_TYPICAL);
            forbidden(test, "1 0", Model.SEQUENTIAL, Model.X86_64);
        }
        forbidden("MP_escapingLocks", "1 0", Model.SEQUENTIAL, Model.X86_64, Model.X86_64_TYPICAL);
    }

    /**
     * Loads speculated above a branch or a null check that guards them: C2 may schedule a plain load
     * above a branch when no barrier intervenes; load scheduling never looked at branches, so the presets had it.
     */
    @Test
    void loadsAboveABranch() {
        for (String test : new String[] {"MP_controlReader", "MP_nullCheckReader"}) {
            allowed(test, "1 0", Model.X86_64_TYPICAL, Model.ARM64_TYPICAL, Model.ARM64);
            forbidden(test, "1 0", Model.SEQUENTIAL, Model.X86_64);
        }
    }

    /** {@code HOTSPOT_ARM}: ARM, with the compiler layer. */
    @Test
    void hotspotOnArm() {
        allowed("MP", "1 0", Model.ARM64_TYPICAL);
        allowed("IRIW", "1 0 1 0", Model.ARM64_TYPICAL);
        allowed("MP_unsharedLocks", "1 0", Model.ARM64_TYPICAL);
        forbidden("MP_volatile", "1 0", Model.ARM64_TYPICAL);
        forbidden("MP_releaseAcquire", "1 0", Model.ARM64_TYPICAL);
        forbidden("MP_releaseDependency", "1 0", Model.ARM64_TYPICAL);
        forbidden("CoRR", "1 0", Model.ARM64_TYPICAL);
        forbidden("IRIW_volatile", "1 0 1 0", Model.ARM64_TYPICAL);
        // C2 schedules two loads through references it can't tell are the same either way round (BasicJMM_05.SameRead),
        // as on x86; the CPU alone keeps them coherent.
        allowed("CoRR_alias", "1 0", Model.ARM64_TYPICAL);
        forbidden("CoRR_alias", "1 0", Model.ARM64);
        forbidden("CoRR_opaque", "1 0", Model.ARM64_TYPICAL);
        allowed("TwoPlusTwoW", "1 1", Model.ARM64_TYPICAL);
    }

    @Test
    void armIriw() {
        allowed("IRIW", "1 0 1 0", Model.ARM64);
        forbidden("IRIW_volatile", "1 0 1 0", Model.ARM64);
        forbidden("IRIW_acquire", "1 0 1 0", Model.ARM64); // Multi-copy atomic: acquire loads are enough.
    }

    @Test
    void oneTrackerForAnyModelsNotionOfOrder() {
        // The same bookkeeping over timestamps (ARM's views) as over the JMM's clocks.
        AddressDependencies<Long> views = new AddressDependencies<>(new Sites(), 0L, Math::max);
        Object box = new Object();
        views.loaded(box, 1, null);   // Loaded at site 1 from a plain write: carries nothing.
        views.loaded(box, 2, 7L);     // Loaded at site 2 from a release at time 7.
        assertEquals(0L, views.dependency(box, new int[] {1}));            // Through the first load: ordered after nothing.
        assertEquals(7L, views.dependency(box, new int[] {2}));
        assertEquals(7L, views.dependency(box, new int[] {1, 2}));
        assertEquals(7L, views.dependency(box, null));                     // Untraced receiver: every load that gave the object.
        assertEquals(7L, views.dependency(box, new int[] {3}));            // A site that never ran: the same fallback.
        assertNull(views.dependency(new Object(), null));
        // Taint, for speculation: a boolean and "or".
        AddressDependencies<Boolean> taint = new AddressDependencies<>(new Sites(), false, Boolean::logicalOr);
        taint.loaded(box, 1, true);
        taint.loaded(box, 2, null);
        assertEquals(true, taint.dependency(box, new int[] {1, 2}));
        assertEquals(false, taint.dependency(box, new int[] {2}));
    }

    /**
     * JDK-8262877 (open): HotSpot's PPC64 volatiles are weaker than the JMM. R_volatile (in {@link #power}) shows it, and
     * so does the bug's own test, SC_volatileLoadStore: only an lwsync between T3's volatile load and volatile store,
     * and herd7's POWER model allows 0 1 1 2 (no hardware has shown it). Our POWER model allows it too, five departures
     * deep (four threads' order and one stale read), past what a search of the cell reaches cheaply: so a script runs
     * the execution herd7 allows. T2 and T3 run (T3 sees y = 1, writes x = 1), T4 reads x = 1, T1 writes x = 2 and
     * reads y = 0, T4 reads x = 2.
     */
    @Test
    void powerVolatilesJdk8262877() {
        allowed("R_volatile", "2 0", Model.POWER);
        assertEquals("0 1 1 2", jdk8262877(MemoryModel.POWER));
        forbidden("SC_volatileLoadStore", "0 1 1 2", Model.ARM32, Model.JMM, Model.SEQUENTIAL);
    }

    /** The herd7-allowed execution of SC_volatileLoadStore under {@code model}: its outcome. */
    private static String jdk8262877(MemoryModel model) {
        nz.rd.determino.Script script = new nz.rd.determino.Script()
                .sees("T1", nz.rd.determino.Script.on("Shared.vy"), "0")
                .runToEnd("T2")
                .runToEnd("T3")
                // Before its second read's sync, a step of its own: taken now, it would pass on what T4 saw to T1's.
                .runUntil("T4", nz.rd.determino.Script.about("barrier"), 2)
                .runToEnd("T1")
                .runToEnd("T4");
        nz.rd.determino.run.Outcome o = Scenario.of(Litmus.class, "SC_volatileLoadStore")
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(model)
                .run(script);
        script.assertFinished();
        return o.label();
    }

    /**
     * POWER, as HotSpot's PPC64 port compiles for it (the mapping's citations are
     * in {@code Mapping.HOTSPOT_PPC64}). Not multi-copy atomic, like ARMv7, so plain IRIW and WRC are allowed; what
     * differs is {@code lwsync} (acquire, release and every fence but {@code fullFence}), which orders every pair but
     * store-load and isn't sequentially consistent with other barriers, and the full {@code sync} placed before a
     * volatile load instead of after a volatile store.
     */
    @Test
    void power() {
        // As on every non-multi-copy-atomic CPU.
        allowed("SB", "0 0", Model.POWER);
        allowed("MP", "1 0", Model.POWER);
        allowed("IRIW", "1 0 1 0", Model.POWER);
        allowed("WRC", "1 1 0", Model.POWER);
        allowed("TwoPlusTwoW", "1 1", Model.POWER);
        // sync: full, and SC with other syncs.
        forbidden("SB_volatile", "0 0", Model.POWER, Model.POWER_TYPICAL);
        forbidden("SB_fullFence", "0 0", Model.POWER);
        forbidden("IRIW_volatile", "1 0 1 0", Model.POWER);
        forbidden("IRIW_fences", "1 0 1 0", Model.POWER);
        forbidden("RWC_fences", "1 0 0", Model.POWER);
        forbidden("WRC_fences", "1 1 0", Model.POWER);
        forbidden("SB_volatileVsFence", "0 0", Model.POWER);
        forbidden("TwoPlusTwoW_volatile", "1 1", Model.POWER);
        // lwsync: message passing and causality, cumulatively.
        forbidden("MP_volatile", "1 0", Model.POWER, Model.POWER_TYPICAL);
        forbidden("MP_releaseAcquire", "1 0", Model.POWER, Model.POWER_TYPICAL);
        forbidden("MP_fences", "1 0", Model.POWER);
        forbidden("WRC_releaseAcquireFences", "1 1 0", Model.POWER);
        forbidden("TwoPlusTwoW_release", "1 1", Model.POWER);
        // ...but not store-load, and not SC: where POWER differs from ARMv7 and AArch64 as HotSpot compiles for them.
        allowed("SB_releaseFence", "0 0", Model.POWER);
        forbidden("SB_releaseFence", "0 0", Model.ARM32, Model.ARM64);
        allowed("IRIW_acquire", "1 0 1 0", Model.POWER);
        forbidden("IRIW_acquire", "1 0 1 0", Model.ARM32, Model.ARM64);
        allowed("SB_volatileStoreAcquireLoad", "0 0", Model.POWER);
        // The full barrier is before a volatile load, not after a volatile store.
        allowed("SB_volatileStorePlainLoad", "0 0", Model.POWER, Model.JMM, Model.ARM64);
        forbidden("SB_volatileStorePlainLoad", "0 0", Model.SEQUENTIAL, Model.X86_64, Model.ARM32);
        // A constructor that wrote a volatile field ends with lwsync on PPC64 only.
        forbidden("MP_volatileConstructor", "0", Model.POWER);
        // R+lwsync+sync is allowed by POWER (no propagation from T1's lwsync through the coherence edge to T2's
        // sync); with volatiles it is how HotSpot compiles R on PPC64, though the JMM forbids 2 0.
        allowed("R_releaseFullFence", "2 0", Model.POWER);
        forbidden("R_releaseFullFence", "2 0", Model.ARM32, Model.ARM64, Model.SEQUENTIAL);
        // HotSpot's PPC64 volatiles let a program see 2 0 here, which the JMM forbids: herd7 (ppc.cat, 2026-12-21)
        // allows R+lwsync+sync and forbids R+sync+sync. A known HotSpot gap, open upstream as JDK-8262877; not
        // checked on hardware. Accepted: the model follows what HotSpot emits, not what the JMM promises.
        allowed("R_volatile", "2 0", Model.POWER);
        forbidden("R_volatile", "2 0", Model.ARM32, Model.ARM64, Model.JMM, Model.SEQUENTIAL);
        allowed("MP_volatileConstructor", "0", Model.ARM64, Model.ARM32, Model.JMM);
        // Load buffering with promises, as on ARMv7.
        allowed("LB", "1 1", Model.POWER_BUFFERING);
        forbidden("LB", "1 1", Model.POWER);
    }

    /**
     * PPC64's acquiring loads are {@code lwz; twi; isync} ({@code ppc.ad}: {@code loadI_ac}; {@code MemBarAcquire} emits
     * nothing), not {@code ld; lwsync}: they order the thread's later accesses but aren't cumulative, so a write after
     * one doesn't carry what the load saw. herd7 ({@code ppc.cat}, 2026-12-21): WRC with ctrl+isync in T2 and T3 is allowed, with {@code lwsync} never; ISA2, whose first
     * thread releases with {@code lwsync}, is never. Until this cell the model used {@code lwsync} and forbade WRC's.
     * ARMv7 and AArch64, as HotSpot compiles for them, forbid them all; so do x86 and herd7's x86tso, not checked here
     * (multi-copy atomic: a bound-3 search each, for no question about acquire).
     */
    @Test
    void powerAcquireIsNotCumulative() {
        allowed("AcquireLoads.WRC_acquirePlain", "1 1 0", Model.POWER, Model.JMM);
        forbidden("AcquireLoads.WRC_acquirePlain", "1 1 0", Model.ARM32, Model.ARM64);
        forbidden("AcquireLoads.ISA2_acquirePlain", "1 1 0", Model.POWER, Model.ARM32, Model.ARM64);
        allowed("AcquireLoads.ISA2_acquirePlain", "1 1 0", Model.JMM);
        forbidden("AcquireLoads.ISA2_volatileField", "1 1 0", Model.POWER, Model.ARM32, Model.ARM64);
        // The same with volatile reads (PPC64: sync before, isync after) and in WWC; a release on the chain, or
        // acquireFence (an lwsync), forbids them. herd7 agrees on every cell (batch6.py in the notes).
        allowed("AcquireLoads.WRC_volatilePlain", "1 1 0", Model.POWER, Model.JMM);
        forbidden("AcquireLoads.WRC_volatilePlain", "1 1 0", Model.ARM32, Model.ARM64);
        forbidden("AcquireLoads.WRC_acquireFence", "1 1 0", Model.POWER, Model.ARM32, Model.ARM64);
        allowed("AcquireLoads.WWC_acquire", "1 1 1", Model.POWER, Model.JMM);
        forbidden("AcquireLoads.WWC_acquire", "1 1 1", Model.ARM32, Model.ARM64);
        forbidden("AcquireLoads.WWC_acquireRelease", "1 1 1", Model.POWER, Model.ARM32, Model.ARM64);
        // A volatile read-modify-write ends with isync on PPC64 too (herd7: WRC+sync-rmw-isync Sometimes).
        allowed("AcquireLoads.WRC_volatileRmw", "1 1 0", Model.POWER, Model.JMM);
        forbidden("AcquireLoads.WRC_volatileRmw", "1 1 0", Model.ARM32, Model.ARM64);
    }

    /**
     * The classic shapes, checked against herd7 (herdtools7 8676ae7, 2026-12-21) per architecture: each Java program
     * translated to PPC, ARMv7, AArch64 and x86 as HotSpot (JDK 21) compiles it ({@code Mapping}), run under
     * {@code ppc.cat}, {@code arm.cat}, {@code aarch64.cat} and {@code x86tso.cat}. Only cells not already elsewhere in this class.
     * The older programs' cells elsewhere were checked against herd7 too; all agree but LB's
     * {@code 1 1} on the weak models, which ours allow only with load buffering on (see {@link #loadBuffering}).
     */
    @Test
    void herd7Catalogue() {
        forbidden("CoRR", "1 0", Model.POWER);
        forbidden("CoWR", "2 1", Model.POWER);
        forbidden("CoRR_opaque", "1 0", Model.POWER);
        forbidden("IRIW_volatile", "1 0 1 0", Model.X86_64);
        forbidden("R_releaseFullFence", "2 0", Model.X86_64);
        forbidden("R_volatile", "2 0", Model.X86_64);
        forbidden("SB_sequenceFences", "0 0", Model.POWER, Model.ARM32);
        forbidden("SB_volatileStoreAcquireLoad", "0 0", Model.ARM32);
        forbidden("ISA2_data", "1 1 0", Model.POWER, Model.X86_64);
        allowed("ISA2_po", "1 1 0", Model.POWER);
        // herd7's arm.cat allows ISA2_po too; our ARM32 needs load buffering for it (see arm32(): ARM32_BUFFERING).
        forbidden("ISA2_po", "1 1 0", Model.X86_64);
        forbidden("LB_control", "1 1", Model.POWER, Model.ARM32, Model.ARM64);
        forbidden("LB_data", "1 1", Model.POWER, Model.ARM32, Model.ARM64);
        allowed("MP_controlReader", "1 0", Model.POWER, Model.ARM32, Model.ARM64);
        forbidden("MP_controlReader", "1 0", Model.X86_64);
        forbidden("MP_storeStoreLoadLoad", "1 0", Model.POWER);
        allowed("MP_volatileFirst", "1 0", Model.POWER);
        allowed("MP_volatileReader", "1 0", Model.POWER);
        allowed("MP_writerFenceOnly", "1 0", Model.POWER);
        allowed("R", "2 0", Model.POWER);
        forbidden("R_fences", "2 0", Model.POWER);
        allowed("S", "2 1", Model.POWER);
        allowed("SB_releaseAcquire", "0 0", Model.POWER); // ARM32: allowedWithin(3) in arm32().
        forbidden("S_fenceData", "2 1", Model.POWER, Model.X86_64);
        allowed("TwoPlusTwoW_volatileFirst", "1 1", Model.POWER);
        forbidden("WRC", "1 1 0", Model.X86_64);
        allowed("WRC_control", "1 1 0", Model.POWER);
        forbidden("WRC_control", "1 1 0", Model.X86_64);
        allowed("WRC_data", "1 1 0", Model.POWER);
        forbidden("WRC_data", "1 1 0", Model.X86_64);
        allowed("WRC_independent", "1 1 0", Model.POWER);
        forbidden("WRC_independent", "1 1 0", Model.X86_64);
    }

    /**
     * herd7's three-thread shapes ({@code examples.litmus.ThreeThread}), each model's cell as herd7 (8676ae7) rules on the
     * program as HotSpot compiles it ({@code ppc.cat}, {@code arm.cat}, {@code aarch64.cat}, {@code x86tso.cat}).
     */
    @Test
    void herd7ThreeThreads() {
        allowed("ThreeThread.SB", "0 0 0", Model.POWER, Model.ARM32, Model.ARM64, Model.X86_64);
        forbidden("ThreeThread.SB", "0 0 0", Model.SEQUENTIAL);
        forbidden("ThreeThread.SB_fullFence", "0 0 0", Model.POWER, Model.ARM32, Model.ARM64, Model.X86_64, Model.SEQUENTIAL);
        forbidden("ThreeThread.SB_volatile", "0 0 0", Model.POWER, Model.ARM32, Model.ARM64, Model.X86_64, Model.SEQUENTIAL);
        // herd7 allows 3.LB on POWER, ARMv7 and AArch64; our models take load buffering for it, as for LB.
        allowed("ThreeThread.LB", "1 1 1", Model.POWER_BUFFERING, Model.ARM32_BUFFERING, Model.ARM64_BUFFERING);
        forbidden("ThreeThread.LB", "1 1 1", Model.POWER, Model.ARM32, Model.ARM64, Model.X86_64, Model.SEQUENTIAL);
        forbidden("ThreeThread.LB_data", "1 1 1", Model.POWER, Model.ARM32, Model.ARM64, Model.X86_64, Model.SEQUENTIAL);
        allowed("ThreeThread.WWC", "2 2 2", Model.POWER, Model.ARM32, Model.ARM64);
        forbidden("ThreeThread.WWC", "2 2 2", Model.X86_64, Model.SEQUENTIAL);
        forbidden("ThreeThread.WWC_releaseFences", "2 2 2", Model.POWER, Model.ARM32, Model.ARM64, Model.X86_64, Model.SEQUENTIAL);
        allowed("ThreeThread.WRWC", "1 0 0", Model.POWER, Model.ARM32, Model.ARM64, Model.X86_64);
        forbidden("ThreeThread.WRWC", "1 0 0", Model.SEQUENTIAL);
        forbidden("ThreeThread.WRWC_fences", "1 0 0", Model.POWER, Model.ARM32, Model.ARM64, Model.X86_64, Model.SEQUENTIAL);
        allowed("ThreeThread.Z6_3", "2 1 0", Model.POWER, Model.ARM32, Model.ARM64);
        forbidden("ThreeThread.Z6_3", "2 1 0", Model.X86_64, Model.SEQUENTIAL);
        forbidden("ThreeThread.Z6_3_fences", "2 1 0", Model.POWER, Model.ARM32, Model.ARM64, Model.X86_64, Model.SEQUENTIAL);
        allowed("ThreeThread.Z6_3_release", "2 1 0", Model.POWER);
        forbidden("ThreeThread.Z6_3_release", "2 1 0", Model.ARM32, Model.ARM64, Model.X86_64, Model.SEQUENTIAL);
        allowed("ThreeThread.TwoW", "2 2 2", Model.POWER, Model.ARM32, Model.ARM64);
        forbidden("ThreeThread.TwoW", "2 2 2", Model.X86_64, Model.SEQUENTIAL);
        forbidden("ThreeThread.TwoW_releaseFences", "2 2 2", Model.POWER, Model.ARM32, Model.ARM64, Model.X86_64, Model.SEQUENTIAL);
    }

    /**
     * Release and acquire across herd7's shapes ({@code examples.litmus.ReleaseAcquire}), each model's cell as herd7
     * rules on the program as HotSpot compiles it. R and RWC tell AArch64 (RCsc {@code STLR}/{@code LDAR}) from the
     * rest; the LB cells hold under load buffering too.
     */
    @Test
    void herd7ReleaseAcquire() {
        forbidden("ReleaseAcquire.ISA2", "1 1 0", Model.POWER, Model.ARM32, Model.ARM64, Model.X86_64, Model.SEQUENTIAL);
        forbidden("ReleaseAcquire.WRC", "1 1 0", Model.POWER, Model.ARM32, Model.ARM64, Model.X86_64, Model.SEQUENTIAL);
        // On ARM64 with a barrier and an STR for the release store, as HotSpot has it; an STLR would forbid this and R.
        allowed("ReleaseAcquire.RWC", "1 0 0", Model.POWER, Model.X86_64, Model.ARM64);
        forbidden("ReleaseAcquire.RWC", "1 0 0", Model.SEQUENTIAL);
        forbidden("ReleaseAcquire.S", "2 1", Model.POWER, Model.ARM32, Model.ARM64, Model.X86_64, Model.SEQUENTIAL);
        allowed("ReleaseAcquire.R", "2 0", Model.POWER, Model.X86_64, Model.ARM64);
        forbidden("ReleaseAcquire.R", "2 0", Model.SEQUENTIAL);
        // ARMv7's release store is DMB; STR: the DMB is a step of its own, whose place among full barriers can come
        // before the other thread's while the store comes after that thread's store.
        allowedWithin(3, "ReleaseAcquire.RWC", "1 0 0", Model.ARM32);
        allowedWithin(3, "ReleaseAcquire.R", "2 0", Model.ARM32);
        for (String lb : new String[] {"LB_release", "LB_acquire", "LB_fences"}) {
            forbidden("ReleaseAcquire." + lb, "1 1", Model.POWER, Model.ARM32, Model.ARM64, Model.X86_64, Model.SEQUENTIAL,
                    Model.POWER_BUFFERING, Model.ARM32_BUFFERING, Model.ARM64_BUFFERING);
        }
        allowed("ReleaseAcquire.MP_acquireFenceOnly", "1 0", Model.POWER, Model.ARM32, Model.ARM64);
        forbidden("ReleaseAcquire.MP_acquireFenceOnly", "1 0", Model.X86_64, Model.SEQUENTIAL);
    }

    /**
     * Reads through a reference just loaded ({@code examples.litmus.Dependency} and Litmus's {@code *Dependency}), each
     * model's cell as herd7 (8676ae7) rules on the program as HotSpot compiles it, the read an address dependency:
     * ordered on POWER, ARMv7 and AArch64 once the writer's stores are, by a release store or a release fence.
     */
    @Test
    void herd7Dependencies() {
        forbidden("MP_releaseDependency", "1 0", Model.POWER, Model.X86_64);
        allowed("MP_plainDependency", "1 0", Model.POWER);
        forbidden("MP_plainDependency", "1 0", Model.X86_64);
        forbidden("WRC_releaseDependency", "1 0", Model.POWER, Model.ARM32, Model.X86_64);
        forbidden("Dependency.MP_fence", "1 0", Model.POWER, Model.ARM32, Model.ARM64, Model.X86_64, Model.SEQUENTIAL);
        allowed("Dependency.WRC_plain", "1 0", Model.POWER, Model.ARM32);
        // AArch64 keeps one store order for all: T1's two stores swap in its buffer, which takes a third departure.
        allowedWithin(3, "Dependency.WRC_plain", "1 0", Model.ARM64);
        forbidden("Dependency.WRC_plain", "1 0", Model.X86_64, Model.SEQUENTIAL);
        forbidden("Dependency.WRC_fence", "1 0", Model.POWER, Model.ARM32, Model.ARM64, Model.X86_64, Model.SEQUENTIAL);
    }
}
