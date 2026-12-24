package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.scoped.Programs;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.Search;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * The anomaly options that are set per scope of code ({@code loadBuffering}, {@code compilerReorderings} and its
 * parts, {@code hoistedReads}, {@code spuriousCasFailures}): each applies to the accesses that a class's code makes.
 * The programs are {@link Programs}, whose two threads run code of {@code examples.scoped.app.App} and
 * {@code examples.scoped.lib.Lib} on fields of a third class. Searches start from
 * {@link Edition#E2026_12_MINIMAL}, so every option here is one the test turns on.
 */
class ScopedAnomaliesTest {
    private static final String APP = "examples.scoped.app.**", LIB = "examples.scoped.lib.**", OTHER = "examples.other.**";

    private static Scenario program(String test, MemoryModel model) {
        return Scenario.of(Programs.class, test).edition(Edition.E2026_12_MINIMAL).memoryModel(model);
    }

    private static SearchResult search(Scenario s, int bound) {
        SearchResult r = s.explore(bound, Reduction.NEEDED_DEPARTURES, 50_000);
        assertTrue(r.complete(), s.describe() + ": more than 50,000 runs");
        return r;
    }

    private static Set<String> outcomes(Scenario s, int bound) {
        return search(s, bound).outcomes().keySet();
    }

    /**
     * Whether some run within the bound ends {@code outcome}: the search stops at the first that does
     * ({@link Search#until}); if none does, it is complete.
     */
    private static boolean finds(Scenario s, int bound, String outcome) {
        // A run found before replays in one run ({@link RecordedSchedules}): keyed by the program, the outcome, and
        // the settings and bound (a digest: they are long), so that a change to any of them searches again.
        String settings = HexFormat.of().formatHex(sha256(s.describe() + " bound " + bound)).substring(0, 12);
        String key = ("scoped/" + s.method + "=" + outcome + "@" + settings).replaceAll("[^A-Za-z0-9._@=+/-]", "_");
        return RecordedSchedules.gives(key, s, o -> o.label().equals(outcome), bound,
                () -> s.search().bound(bound).reduction(Reduction.NEEDED_DEPARTURES).maxRuns(50_000)
                        .until(o -> o.label().equals(outcome)).run());
    }

    private static byte[] sha256(String text) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean finds(Scenario s, int bound, java.util.function.Predicate<nz.rd.determino.run.Outcome> wanted) {
        SearchResult r = s.search().bound(bound).reduction(Reduction.NEEDED_DEPARTURES).maxRuns(50_000)
                .until(wanted).run();
        assertTrue(r.sought().isPresent() || r.complete(), s.describe() + ": more than 50,000 runs");
        return r.sought().isPresent();
    }

    private static boolean hangs(Scenario s) {
        return finds(s.timeLimit(Duration.ofSeconds(10)), 2, o -> o.label().startsWith("TIME_LIMIT") || o.label().startsWith("STEP_LIMIT"));
    }

    // loadBuffering

    @Test
    void loadBufferingAppliesWhereEitherReadersCodeIsInScope() {
        Scenario lb = program("lb", MemoryModel.JMM);
        assertFalse(outcomes(lb, 3).contains("1 1"));
        assertTrue(finds(lb.loadBuffering(), 3, "1 1"));
        // 1 1 takes one thread's load going after its store: either thread's.
        assertTrue(finds(lb.loadBuffering(APP), 3, "1 1"));
        assertTrue(finds(lb.loadBuffering(LIB), 3, "1 1"));
        assertFalse(outcomes(lb.loadBuffering(OTHER), 3).contains("1 1"), "a scope with neither thread's code");
        assertTrue(finds(lb.loadBuffering().without(Option.LOAD_BUFFERING, APP), 3, "1 1"), "Lib's load still goes late");
        assertFalse(outcomes(lb.loadBuffering().without(Option.LOAD_BUFFERING, "examples.scoped.**"), 3).contains("1 1"));
    }

    @Test
    void aScopeThatHoldsEveryClassIsAsTheWholeProgram() {
        SearchResult all = search(program("lb", MemoryModel.JMM).loadBuffering(), 3);
        SearchResult scoped = search(program("lb", MemoryModel.JMM).loadBuffering("examples.**"), 3);
        assertEquals(all.outcomes().keySet(), scoped.outcomes().keySet());
        assertEquals(all.runs(), scoped.runs());
    }

    @Test
    void loadBufferingInAScopeFindsTheSameOutcomeInFewerRuns() {
        SearchResult all = search(program("lb", MemoryModel.JMM).loadBuffering(), 3);
        SearchResult scoped = search(program("lb", MemoryModel.JMM).loadBuffering(APP), 3);
        assertTrue(scoped.outcomes().containsKey("1 1"));
        assertTrue(scoped.runs() < all.runs(), "runs " + scoped.runs() + " scoped, " + all.runs() + " not");
    }

    @Test
    void underX86LoadBufferingIsOnlyWhereTheCompilerLayerIs() {
        Scenario lb = program("lb", MemoryModel.X86_64);
        assertTrue(finds(lb.compilerReorderings().loadBuffering(), 3, "1 1"));
        assertTrue(finds(lb.compilerReorderings(APP).loadBuffering(), 3, "1 1"));
        assertTrue(finds(lb.compilerReorderings().loadBuffering(LIB), 3, "1 1"));
        assertFalse(outcomes(lb.compilerReorderings(APP).loadBuffering(LIB), 3).contains("1 1"), "the layer in App's code, the option in Lib's");
    }

    // compilerReorderings and its parts

    @Test
    void storeSchedulingIsForTheCodeThatStores() {
        Scenario mp = program("mpAppWrites", MemoryModel.X86_64).compilerReorderings().storeScheduling(false).loadScheduling(false);
        assertFalse(outcomes(mp, 3).contains("1 0"), "TSO keeps the order of stores and of loads");
        assertTrue(finds(mp.storeScheduling(APP), 3, "1 0"));
        assertFalse(outcomes(mp.storeScheduling(LIB), 3).contains("1 0"), "Lib only reads");
    }

    /**
     * An atomic's {@code setPlain} and a byte view's plain store are scheduled where the code that calls them is in
     * scope, as a field's store is (review item A5: they followed the setting for the whole program).
     */
    @Test
    void atomicsAndByteViewsPlainStoresAreScheduledForTheCodeThatStores() {
        for (String test : List.of("mpAppSetsPlain", "mpAppWritesByteView")) {
            Scenario mp = program(test, MemoryModel.X86_64).compilerReorderings().storeScheduling(false).loadScheduling(false);
            assertFalse(outcomes(mp, 3).contains("1 0"), test);
            assertTrue(finds(mp.storeScheduling(APP), 3, "1 0"), test);
            assertFalse(outcomes(mp.storeScheduling(LIB), 3).contains("1 0"), test + ": Lib only reads");
        }
    }

    @Test
    void loadSchedulingIsForTheCodeThatLoads() {
        Scenario mp = program("mpAppWrites", MemoryModel.X86_64).compilerReorderings().storeScheduling(false).loadScheduling(false);
        assertTrue(finds(mp.loadScheduling(LIB), 3, "1 0"));
        assertFalse(outcomes(mp.loadScheduling(APP), 3).contains("1 0"), "App only writes");
    }

    @Test
    void theCompilerLayerInAScopeBringsItsPartsThere() {
        Scenario mp = program("mpAppWrites", MemoryModel.X86_64);
        assertFalse(outcomes(mp, 3).contains("1 0"));
        assertTrue(finds(mp.compilerReorderings(APP), 3, "1 0"), "App's stores");
        assertTrue(finds(mp.compilerReorderings(LIB), 3, "1 0"), "Lib's loads");
        assertFalse(outcomes(mp.compilerReorderings(OTHER), 3).contains("1 0"));
        // Off for the writer's code, and the reader's loads kept in order: nothing left to reorder.
        assertFalse(outcomes(mp.compilerReorderings().without(Option.COMPILER_REORDERINGS, APP).loadScheduling(false), 3).contains("1 0"));
        assertFalse(outcomes(mp.compilerReorderings().without(Option.COMPILER_REORDERINGS, "examples.scoped.**"), 3).contains("1 0"));
    }

    @Test
    void theLayerOffInAScopeUnderAnEditionThatHasItOn() {
        Scenario typical = Scenario.of(Programs.class, "mpAppWrites").edition(Edition.E2026_12_TYPICAL).memoryModel(MemoryModel.X86_64);
        assertTrue(finds(typical, 3, "1 0"));
        assertFalse(outcomes(typical.without(Option.COMPILER_REORDERINGS, "examples.scoped.**"), 3).contains("1 0"));
        assertTrue(finds(typical.without(Option.COMPILER_REORDERINGS, LIB), 3, "1 0"), "App's stores");
        // Off for the program and on in a scope: the parts the anomalies had on come with it there.
        assertTrue(finds(typical.compilerReorderings(false).compilerReorderings(APP), 3, "1 0"));
        assertFalse(outcomes(typical.compilerReorderings(false).compilerReorderings(OTHER), 3).contains("1 0"));
    }

    /**
     * A barrier holds wherever it is: only the widening (which stores and loads may go out of order) is by scope. A
     * volatile store in Lib's code, between App's two plain stores, keeps them in order though only App's code is in
     * scope.
     */
    @Test
    void aBarrierInCodeOutOfScopeStillOrdersTheCodeInScope() {
        assertTrue(finds(program("mpAppWrites", MemoryModel.X86_64).compilerReorderings(APP), 3, "1 0"));
        assertFalse(outcomes(program("mpAppWritesAroundLibsBarrier", MemoryModel.X86_64).compilerReorderings(APP), 3).contains("1 0"));
        assertFalse(outcomes(program("mpAppWritesWithBarrier", MemoryModel.X86_64).compilerReorderings(APP), 3).contains("1 0"));
    }

    /**
     * What a load in code out of scope saw still binds the loads in scope after it: a read through a reference isn't
     * scheduled before the load that gave the reference, and a second read of a location doesn't go back behind the
     * first. They were: a load out of scope left no record, so App's read through Lib's reference gave the object
     * before it was published ({@code 0}), and App's read of a static went behind Lib's ({@code 1 0}).
     */
    @Test
    void aLoadOutOfScopeStillBindsTheLoadsInScopeAfterIt() {
        for (MemoryModel model : List.of(MemoryModel.X86_64, MemoryModel.ARM64)) {
            if (model == MemoryModel.X86_64) { // ARM64 reorders the writer's stores: 0 is its own there.
                Scenario dependency = program("dependencyAcrossClasses", model).compilerReorderings().storeScheduling(false);
                assertFalse(outcomes(dependency, 3).contains("0"));
                assertFalse(outcomes(dependency.loadScheduling(false).loadScheduling(APP), 3).contains("0"));
                assertFalse(outcomes(program("dependencyAcrossClasses", model).compilerReorderings(APP), 3).contains("0"));
            }
            Scenario coherence = program("coherenceAcrossClasses", model).compilerReorderings();
            assertFalse(outcomes(coherence, 3).contains("1 0"), model.toString());
            assertFalse(outcomes(coherence.loadScheduling(false).loadScheduling(APP), 3).contains("1 0"), model.toString());
            assertFalse(outcomes(program("coherenceAcrossClasses", model).compilerReorderings(APP), 3).contains("1 0"), model.toString());
        }
    }

    /**
     * Loading a class is the sandbox's work and no part of the run, whichever run of a search first needs the class.
     * It was a part: the streams the bytes are read through took the run's locks (a compiler barrier each), in that
     * run and in no other, so the search's replay of a prefix found other choices than it had recorded.
     */
    @Test
    void aClassFirstLoadedInALaterRunOfASearchChangesNoRun() {
        SearchResult r = program("mpAppWrites", MemoryModel.X86_64)
                .compilerReorderings(LIB)
                .explore(3, Reduction.NONE, 50_000);
        assertEquals(Set.of("1 1", "0 0", "0 1", "1 0"), r.outcomes().keySet());
    }

    /** The reduction prunes by a dependence relation that scopes must not narrow: with it and without, the same outcomes. */
    @Test
    void theReductionLosesNoOutcomeOfAScopedSearch() {
        for (Scenario s : List.of(program("mpAppWrites", MemoryModel.X86_64).compilerReorderings(APP),
                program("mpAppWrites", MemoryModel.X86_64).compilerReorderings(LIB),
                program("mpAppWrites", MemoryModel.X86_64).compilerReorderings().loadScheduling(false).loadScheduling(LIB).without(Option.STORE_SCHEDULING, LIB),
                program("mpAppWritesAroundLibsBarrier", MemoryModel.X86_64).compilerReorderings(APP),
                program("lb", MemoryModel.X86_64).compilerReorderings(APP).loadBuffering(),
                program("lb", MemoryModel.JMM).loadBuffering(LIB),
                program("mpAppWrites", MemoryModel.ARM64).compilerReorderings(LIB))) {
            SearchResult none = s.explore(3, Reduction.NONE, 50_000);
            assertTrue(none.complete(), s.describe());
            assertEquals(none.outcomes().keySet(), outcomes(s, 3), s.describe());
        }
    }

    /** Classes of one simple name in two packages are two classes: their accesses were keyed by the simple name. */
    @Test
    void classesOfOneSimpleNameInTwoPackagesAreToldApart() {
        Scenario mp = program("mpLibsReaderReads", MemoryModel.X86_64).compilerReorderings().storeScheduling(false).loadScheduling(false);
        assertTrue(finds(mp.loadScheduling("examples.scoped.lib.Reader"), 3, "1 0"));
        assertFalse(outcomes(mp.loadScheduling("examples.scoped.app.Reader"), 3).contains("1 0"));
    }

    /**
     * The cost: under X86_64 the compiler layer for the code under test only finds the same bug in fewer runs than
     * the layer for the whole program, whose library's stores and loads are then scheduled too. (Under the JMM and
     * ARM64 the bare model already reorders the library's accesses, and the scope saves next to nothing.)
     */
    @Test
    void theLayerForTheCodeUnderTestFindsTheSameBugInFewerRuns() {
        Scenario s = Scenario.of(examples.scoped.app.Publication.class, "run").edition(Edition.E2026_12_MINIMAL).memoryModel(MemoryModel.X86_64);
        assertFalse(search(s, 2).outcomes().containsKey("unpublished"), "the bug needs the compiler's reordering");
        SearchResult all = search(s.compilerReorderings().loadBuffering(), 2);
        SearchResult scoped = search(s.compilerReorderings(APP).loadBuffering(APP), 2);
        assertTrue(all.outcomes().containsKey("unpublished"));
        assertTrue(scoped.outcomes().containsKey("unpublished"));
        assertTrue(scoped.runs() < all.runs(), "runs " + scoped.runs() + " scoped, " + all.runs() + " not");
    }

    // hoistedReads

    @Test
    void aReadIsHoistedWhereTheLoopsCodeIsInScope() {
        for (MemoryModel model : List.of(MemoryModel.SEQUENTIAL, MemoryModel.JMM)) {
            assertFalse(hangs(program("spinInApp", model)));
            assertTrue(hangs(program("spinInApp", model).hoistedReads()));
            assertTrue(hangs(program("spinInApp", model).hoistedReads(APP)));
            assertFalse(hangs(program("spinInApp", model).hoistedReads(LIB)));
            assertTrue(hangs(program("spinInLib", model).hoistedReads(LIB)));
            assertFalse(hangs(program("spinInLib", model).hoistedReads(APP)));
            assertFalse(hangs(program("spinInLib", model).hoistedReads().without(Option.HOISTED_READS, LIB)));
        }
    }

    /**
     * Whose code a hoisted read is: the class with the field read, not the class with the loop. A loop that reads
     * through another class's getter (which the compiler inlines) hangs when the getter's class is in scope.
     */
    @Test
    void aReadThroughAnotherClassesGetterIsThatClassesCode() {
        assertTrue(hangs(program("spinThroughLibsGetter", MemoryModel.SEQUENTIAL).hoistedReads()));
        assertTrue(hangs(program("spinThroughLibsGetter", MemoryModel.SEQUENTIAL).hoistedReads(LIB)));
        assertFalse(hangs(program("spinThroughLibsGetter", MemoryModel.SEQUENTIAL).hoistedReads("examples.scoped.Programs")));
        assertFalse(hangs(program("spinThroughLibsGetter", MemoryModel.SEQUENTIAL).hoistedReads(APP)));
    }

    // spuriousCasFailures

    @Test
    void aWeakCasFailsSpuriouslyWhereItsCodeIsInScope() {
        for (MemoryModel model : MemoryModel.values()) {
            Scenario cas = program("weakCas", model);
            assertEquals(Set.of("true true"), outcomes(cas, 2), model.toString());
            assertEquals(Set.of("true true", "false true", "true false", "false false"), outcomes(cas.spuriousCasFailures(), 2), model.toString());
            assertEquals(Set.of("true true", "false true"), outcomes(cas.spuriousCasFailures(APP), 2), model.toString());
            assertEquals(Set.of("true true", "true false"), outcomes(cas.spuriousCasFailures(LIB), 2), model.toString());
            assertEquals(Set.of("true true", "false true"), outcomes(cas.spuriousCasFailures().without(Option.SPURIOUS_CAS_FAILURES, LIB), 2), model.toString());
        }
    }

    /**
     * A weak compare-and-set through a byte view is its caller's code's, as an atomic's is (review item A5): a direct
     * buffer's view on every JDK, and a byte[]'s where the JDK gives it atomic access modes (JDK 21; from JDK 25 the
     * JDK throws, and so does the run).
     */
    @Test
    void aByteViewsWeakCasFailsSpuriouslyWhereItsCallersCodeIsInScope() {
        boolean byteArrayAtomics = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.nativeOrder())
                .isAccessModeSupported(VarHandle.AccessMode.WEAK_COMPARE_AND_SET_PLAIN);
        assertEquals(Runtime.version().feature() < 25, byteArrayAtomics);
        if (!byteArrayAtomics) {
            Outcome o = program("weakCasByteView", MemoryModel.SEQUENTIAL).run(Oracle.usual());
            assertEquals(Outcome.Kind.THREW, o.kind(), o.toString());
            assertTrue(o.toString().contains("UnsupportedOperationException: weakCompareAndSetPlain"), o.toString());
        }
        for (String test : byteArrayAtomics ? List.of("weakCasByteView", "weakCasBufferView") : List.of("weakCasBufferView")) {
            for (MemoryModel model : List.of(MemoryModel.SEQUENTIAL, MemoryModel.JMM)) {
                Scenario cas = program(test, model);
                String what = test + " " + model;
                assertEquals(Set.of("true true"), outcomes(cas, 2), what);
                assertEquals(Set.of("true true", "false true", "true false", "false false"), outcomes(cas.spuriousCasFailures(), 2), what);
                assertEquals(Set.of("true true", "false true"), outcomes(cas.spuriousCasFailures(APP), 2), what);
                assertEquals(Set.of("true true", "true false"), outcomes(cas.spuriousCasFailures(LIB), 2), what);
            }
        }
    }

    /**
     * A known gap, pinned as it is today: with the
     * JDK's concurrency classes inside, an atomic's weak compare-and-set is made by the JDK's copy through
     * {@code Unsafe}, where the class whose code asked isn't known. So it follows the setting for the whole program,
     * and a scope, the caller's or the JDK class's, doesn't reach it.
     */
    @Test
    void withJdkConcurrencyInsideAnAtomicsWeakCasFollowsTheWholeProgramsSetting() {
        Scenario cas = program("weakCas", MemoryModel.SEQUENTIAL).treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY);
        Set<String> every = Set.of("true true", "false true", "true false", "false false");
        assertEquals(every, outcomes(cas.spuriousCasFailures(), 2));
        assertEquals(Set.of("true true"), outcomes(cas.spuriousCasFailures(APP), 2), "the caller's scope doesn't reach it");
        assertEquals(Set.of("true true"), outcomes(cas.spuriousCasFailures("java.util.concurrent.**"), 2), "nor the JDK class's");
        assertEquals(every, outcomes(cas.spuriousCasFailures().without(Option.SPURIOUS_CAS_FAILURES, "java.util.concurrent.**"), 2));
    }

    // lockElision, lockCoarsening

    @Test
    void anUnsharedLockIsElidedWhereItsCodeIsInScope() {
        Scenario locks = program("unsharedLocks", MemoryModel.X86_64).compilerReorderings();
        assertTrue(finds(locks, 3, "1 0"));
        assertFalse(outcomes(locks.lockElision(false), 3).contains("1 0"), "both locks kept: barriers");
        assertTrue(finds(locks.lockElision(false).lockElision(APP), 3, "1 0"), "the writer's elided: its stores reorder");
        assertTrue(finds(locks.lockElision(false).lockElision(LIB), 3, "1 0"), "the reader's elided: its loads reorder");
        assertFalse(outcomes(locks.without(Option.LOCK_ELISION, OTHER).lockElision(false), 3).contains("1 0"));
    }

    @Test
    void blocksAreCoarsenedWhereTheirCodeIsInScope() {
        Scenario app = program("twoBlocksInApp", MemoryModel.X86_64).compilerReorderings().loadScheduling(false);
        assertTrue(finds(app, 4, "1 0"), "one block, whose stores reorder");
        assertFalse(outcomes(app.lockCoarsening(false), 4).contains("1 0"));
        assertTrue(finds(app.lockCoarsening(false).lockCoarsening(APP), 4, "1 0"));
        assertFalse(outcomes(app.lockCoarsening(false).lockCoarsening(LIB), 4).contains("1 0"));
        Scenario lib = program("twoBlocksInLib", MemoryModel.X86_64).compilerReorderings().loadScheduling(false);
        assertTrue(finds(lib.lockCoarsening(false).lockCoarsening(LIB), 4, "1 0"));
        assertFalse(outcomes(lib.lockCoarsening().without(Option.LOCK_COARSENING, LIB), 4).contains("1 0"));
    }

    // Forms, refusals, replay

    @Test
    void theScopedFormsAreInDescribeAndByNameAndResetClearsThem() {
        Scenario s = program("mpAppWrites", MemoryModel.X86_64).compilerReorderings().without(Option.COMPILER_REORDERINGS, LIB).storeScheduling(APP)
                .hoistedReads("examples.scoped.app.App").spuriousCasFailures(false).spuriousCasFailures(APP);
        assertEquals("X86_64 2026-12-minimal compilerReorderings compilerReorderings(examples.scoped.lib.**)=false"
                + " hoistedReads(examples.scoped.app.App) storeScheduling(examples.scoped.app.**)"
                + " spuriousCasFailures(examples.scoped.app.**)", s.describe());
        Scenario byName = program("mpAppWrites", MemoryModel.X86_64);
        for (String o : List.of("compilerReorderings", "compilerReorderings(examples.scoped.lib.**)=false", "storeScheduling(examples.scoped.app.**)",
                "hoistedReads(examples.scoped.app.App)", "spuriousCasFailures=false", "spuriousCasFailures(examples.scoped.app.**)")) {
            byName = Option.with(byName, o);
        }
        assertEquals(s.describe(), byName.describe());
        assertEquals("X86_64 2026-12-minimal compilerReorderings compilerReorderings(examples.scoped.lib.**)=false",
                s.reset(Option.STORE_SCHEDULING).reset(Option.HOISTED_READS).reset(Option.SPURIOUS_CAS_FAILURES).describe());
        assertEquals("X86_64 2026-12-minimal", s.reset(Option.STORE_SCHEDULING).reset(Option.HOISTED_READS).reset(Option.SPURIOUS_CAS_FAILURES)
                .reset(Option.COMPILER_REORDERINGS).describe());
    }

    @Test
    void theProgramWideSettingLeavesTheScopes() {
        Scenario lb = program("lb", MemoryModel.JMM).loadBuffering(APP).loadBuffering(false);
        assertEquals("JMM 2026-12-minimal loadBuffering(examples.scoped.app.**)", lb.describe());
        assertTrue(finds(lb, 3, "1 1"));
    }

    @Test
    void withNoScopeTheMachineHasNoneToLookUp() {
        assertNull(program("lb", MemoryModel.JMM).loadBuffering().settings.codeScopes());
        assertNotNull(program("lb", MemoryModel.JMM).loadBuffering(APP).settings.codeScopes());
        assertNull(program("lb", MemoryModel.JMM).loadBuffering(APP).reset(Option.LOAD_BUFFERING).settings.codeScopes());
    }

    @Test
    void anOptionInAScopeIsRefusedWhereItIsRefusedForTheProgram() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> search(program("mpAppWrites", MemoryModel.X86_64).storeScheduling(APP), 1));
        assertTrue(e.getMessage().startsWith("storeScheduling() requires compilerReorderings(), which is off"), e.getMessage());
        e = assertThrows(IllegalArgumentException.class, () -> search(program("lb", MemoryModel.SEQUENTIAL).loadBuffering(APP), 1));
        assertTrue(e.getMessage().startsWith("loadBuffering() needs a memory model that allows it"), e.getMessage());
        e = assertThrows(IllegalArgumentException.class, () -> search(program("lb", MemoryModel.X86_64).loadBuffering(APP), 1));
        assertTrue(e.getMessage().startsWith("loadBuffering() needs a memory model that allows it"), e.getMessage());
        e = assertThrows(IllegalArgumentException.class, () -> search(program("mpAppWrites", MemoryModel.SEQUENTIAL).compilerReorderings(APP), 1));
        assertTrue(e.getMessage().startsWith("compilerReorderings() needs a memory model with stores to reorder"), e.getMessage());
        // Off in a scope asks for nothing.
        assertFalse(outcomes(program("mpAppWrites", MemoryModel.SEQUENTIAL).without(Option.COMPILER_REORDERINGS, APP), 2).contains("1 0"));
        // A part in one scope and the layer in another: not refused, and the part applies nowhere. A known gap, pinned.
        assertFalse(outcomes(program("mpAppWrites", MemoryModel.X86_64).compilerReorderings(OTHER).storeScheduling(APP), 3).contains("1 0"));
        assertThrows(IllegalArgumentException.class, () -> program("lb", MemoryModel.JMM).loadBuffering("examples#run"));
        assertThrows(IllegalArgumentException.class, () -> program("lb", MemoryModel.JMM).loadBuffering("examples..x"));
    }

    @Test
    void aScheduleFoundUnderScopesReplaysAndRecordsThem() {
        Scenario s = program("mpAppWrites", MemoryModel.X86_64).compilerReorderings(APP);
        Schedule found = search(s, 3).schedules().get("1 0");
        assertEquals("1 0", s.replay(found).label());
        assertTrue(found.text().contains("compilerReorderings(examples.scoped.app.**)"), found.text());
        assertEquals("1 0", s.replay(Schedule.parse(found.text())).label());
    }
}
