package nz.rd.determino;

import java.time.Duration;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.litmus.Litmus;
import java.util.Set;
import nz.rd.determino.internal.engine.AgentView;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

/**
 * The JIT compiler layer. Load hoisting is {@code hoistedReads()}; {@code compilerReorderings()} adds the reordering
 * of plain stores under TSO (HotSpot on x86). Store sinking out of loops is not modelled.
 */
class CompilerTest {
    /** Under 2026-12-minimal: these tests turn the compiler's options on by hand, against the models without them. */
    private static Scenario litmus(String test) {
        return Scenario.of(Litmus.class, test).edition(Edition.E2026_12_MINIMAL);
    }

    /**
     * What were the HOTSPOT_X86 and HOTSPOT_ARM presets: x86_64 and AArch64 with the compiler layer and load buffering
     * on, as a production JVM compiles for them.
     */
    record Compiled(String name, MemoryModel cpu) {
        Scenario on(Scenario s) {
            return s.memoryModel(cpu).compilerReorderings().loadBuffering();
        }

        @Override
        public String toString() {
            return name;
        }
    }

    static final Compiled HOTSPOT_X86 = new Compiled("HOTSPOT_X86", MemoryModel.X86_64);
    static final Compiled HOTSPOT_ARM = new Compiled("HOTSPOT_ARM", MemoryModel.ARM64);
    static final Compiled[] HOTSPOT = {HOTSPOT_X86, HOTSPOT_ARM};

    /**
     * T1 spins on {@code x} with a hoistable read: it reads 0, T2 sets x, and T1's next read keeps the 0 it read
     * before (the read hoisted out of its loop), so T1 spins for good. One guided run in place of random runs until one
     * hangs.
     */
    private static void hangsOnceHoisted(Scenario s, String what) {
        s = s.stepLimit(STUCK_STEPS);
        Script script = new Script()
                .choose("T1", Script.on("Shared.x"), "keeps 0")
                .runUntil("T1", Script.on("Shared.x"), 2)
                .runToEnd("T2")
                .runToEnd("T1");
        Outcome o = s.run(script);
        script.assertFinished();
        assertTrue(stuck(o.label()), what + ": " + o.label() + " " + script.log());
        assertEquals(o.label(), s.replay(o.schedule()).label(), what + ": its schedule replays");
    }

    /**
     * Message passing's {@code 1 0} under HotSpot on x86 from a writer whose blocks are coarsened into one: the
     * compiler puts the store to y ahead of the store to x in T1's buffer, and T2 reads both while T1 is between
     * draining y and draining x at its unlock. One guided run in place of thousands of random ones.
     */
    private static void coarsenedOnX86(String test) {
        Scenario s = HOTSPOT_X86.on(litmus(test));
        Script script = new Script()
                .choose("T1", Script.anywhere(), "coarsened into this one")
                .choose("T1", Script.on("Shared.y"), "ahead of the store to Shared@t#1.x")
                .runUntil("T1", Script.about("store reaches memory"), 2)
                .runToEnd("T2")
                .runToEnd("T1");
        Outcome o = s.run(script);
        script.assertFinished();
        assertEquals("1 0", o.label(), test + " " + script.log());
        assertEquals("1 0", s.replay(o.schedule()).label(), test + ": its schedule replays");
    }

    /**
     * A step limit for runs expected to hang: a spin that ends does so in a few hundred steps, and a hung run to the
     * default limit (1,000,000) costs seconds, twice with its replay.
     */
    private static final long STUCK_STEPS = 20_000;

    private static boolean stuck(String label) {
        return label.startsWith("STEP_LIMIT") || label.startsWith("TIME_LIMIT") || label.startsWith("DEADLOCK");
    }

    /** A coarsenedEnd hook before an instruction the rewrite replaces: the method keeps its body. */
    @Test
    void aBranchBetweenCoarsenableBlocksMayStartWithAReplacedInstruction() {
        LibRuns.assertOnly("x 1 1", 3, Scenario.main(examples.CoarsenableThenJdkStatic.class).edition(Edition.E2026_12_MINIMAL));
    }

    /**
     * A search carries ops from one run to the next (sleep sets): an op's targets mean the same in every run, so two
     * runs' ops conflict as one run's do. Under TSO with the compiler layer, plain accesses touch the order of writes.
     */
    @Test
    void opsConflictAcrossRunsAsWithinOne() {
        Scenario s = litmus("MP").memoryModel(MemoryModel.X86_64).compilerReorderings();
        java.util.List<java.util.List<nz.rd.determino.internal.engine.Op>> runs = new java.util.ArrayList<>();
        for (int run = 0; run < 2; run++) {
            java.util.List<nz.rd.determino.internal.engine.Op> ops = new java.util.ArrayList<>();
            nz.rd.determino.internal.engine.Engine.run(s.body(), s.configure(new nz.rd.determino.internal.engine.Config(Oracle.usual())).listening(v -> ops.add(AgentView.of(v).op())));
            runs.add(ops);
        }
        java.util.List<nz.rd.determino.internal.engine.Op> a = runs.get(0), b = runs.get(1);
        assertEquals(a.toString(), b.toString(), "the usual run, twice");
        int ordered = 0;
        for (int i = 0; i < a.size(); i++) {
            for (int j = i + 1; j < a.size(); j++) {
                boolean within = a.get(i).conflicts(a.get(j));
                assertEquals(within, a.get(i).conflicts(b.get(j)), a.get(i) + " against " + a.get(j));
                ordered += within ? 1 : 0;
            }
        }
        assertTrue(ordered > 0);
    }

    @Test
    void aSpinOnAPlainFlagCanSpinForeverOnceCompiled() {
        LibRuns.finds(litmus("Spin").memoryModel(MemoryModel.JMM).hoistedReads().timeLimit(Duration.ofSeconds(10)).stepLimit(STUCK_STEPS), CompilerTest::stuck, 2000, "compiler Spin JMM");
        LibRuns.assertOnly("1", 60, litmus("Spin"));
    }

    @Test
    void aSpinOnAPlainFlagCanSpinForeverOnceCompiledEvenUnderSc() {
        LibRuns.finds(litmus("Spin").hoistedReads().timeLimit(Duration.ofSeconds(10)).stepLimit(STUCK_STEPS), CompilerTest::stuck, 2000, "compiler Spin SC");
    }

    /** Hotspot gap 7: under ARM {@code hoistedReads()} was silently ignored, and a plain spin always ended. */
    @Test
    void aSpinOnAPlainFlagCanSpinForeverOnceCompiledOnArm() {
        Scenario arm = litmus("Spin").memoryModel(MemoryModel.ARM64).hoistedReads().timeLimit(Duration.ofSeconds(10));
        LibRuns.finds(arm.stepLimit(STUCK_STEPS), CompilerTest::stuck, 2000, "compiler Spin ARM");
        for (String test : new String[] {"Spin_volatile", "Spin_opaque", "Spin_call"}) {
            LibRuns.assertOnly("1", 60, litmus(test).memoryModel(MemoryModel.ARM64).hoistedReads().timeLimit(Duration.ofSeconds(10)));
        }
    }

    @Test
    void volatileReadsAreNotHoisted() {
        LibRuns.assertOnly("1", 60, litmus("Spin_volatile").memoryModel(MemoryModel.JMM).hoistedReads());
    }

    @Test
    void opaqueReadsAreNotHoisted() {
        // jcstress BasicJMM_04_Progress.OpaqueSpin: opaque reads make progress, so a hang is forbidden.
        LibRuns.assertOnly("1", 60, litmus("Spin_opaque").memoryModel(MemoryModel.JMM).hoistedReads().timeLimit(Duration.ofSeconds(10)));
        LibRuns.assertOnly("1", 60, litmus("Spin_opaque").hoistedReads().timeLimit(Duration.ofSeconds(10)));
        LibRuns.assertOnly("1", 60, litmus("Spin_opaque").memoryModel(MemoryModel.X86_64).hoistedReads().timeLimit(Duration.ofSeconds(10)));
    }

    /**
     * A thread's reads of a field are never hoisted past its own store to it. They were: under every model a loop's
     * plain read could keep its first value after the loop's own stores, so a single thread counting to 3 got
     * {@code 1 1} (and JCTools' {@code SpscArrayQueue}, alone, overwrote its own elements).
     */
    @Test
    void aThreadsOwnStoresEndAHoistedRead() {
        for (MemoryModel model : MemoryModel.values()) {
            LibRuns.assertOnly("3 3", 60, litmus("Count_own").memoryModel(model).hoistedReads());
        }
        LibRuns.assertOnly("3 3", 60, litmus("Count_own").memoryModel(MemoryModel.X86_64).compilerReorderings());
    }

    /**
     * No load is scheduled above an acquiring Unsafe, array VarHandle or atomic load. It was: the compiler barrier was
     * taken before the access, so under HOTSPOT_X86 the payload's load could see memory as it was before the element's
     * ({@code 0}), and JCTools' SpscArrayQueue.peek returned an item with its payload unwritten.
     */
    @Test
    void anAcquiringLoadThroughUnsafeOrAnAtomicOrdersLaterLoads() {
        for (String how : new String[] {"unsafe", "vh", "atomic"}) {
            java.util.Map<String, java.util.function.UnaryOperator<Scenario>> models = new java.util.LinkedHashMap<>();
            models.put("X86_64", s -> s.memoryModel(MemoryModel.X86_64));
            for (Compiled c : HOTSPOT) {
                models.put(c.name(), c::on);
            }
            for (var model : models.entrySet()) {
                assertEquals(Set.of("null", "7"), model.getValue().apply(Scenario.of(examples.litmus.OrderedMp.class, "run", how))
                        .explore(3, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES).outcomes().keySet(), how + " " + model.getKey());
            }
        }
    }

    @Test
    void readsAcrossACallAreNotHoisted() {
        LibRuns.assertOnly("1", 60, litmus("Spin_call").memoryModel(MemoryModel.JMM).hoistedReads());
    }

    /**
     * Hotspot3: which calls end a hoisted read is what C2 inlines. Probed on HotSpot 21 (x86_64): a plain spin hangs
     * with a small method of the program's in the loop, and with {@code Math.max}, {@code Integer.valueOf},
     * {@code ArrayList.get}, {@code String.charAt} or {@code System.nanoTime} (inlined or intrinsics that touch no
     * memory); it ends with a method too big to inline (over FreqInlineSize, 325 bytes) or a recursion. Before, a big or
     * recursive method of the program's was no barrier, so determino hung where HotSpot can't.
     */
    @Test
    void callsC2InlinesAreNoBarrierAndOthersAre() {
        for (Compiled m : HOTSPOT) {
            for (String test : new String[] {"Spin_smallCall", "Spin_jdkCalls", "Spin_nanoTime"}) {
                hangsOnceHoisted(m.on(litmus(test)).timeLimit(Duration.ofSeconds(10)), test + " under " + m);
            }
            for (String test : new String[] {"Spin_bigCall", "Spin_recursiveCall"}) {
                LibRuns.assertOnly("1", 100, m.on(litmus(test)).timeLimit(Duration.ofSeconds(10)));
            }
        }
        LibRuns.assertOnly("1", 100, litmus("Spin_bigCall").hoistedReads().timeLimit(Duration.ofSeconds(10)));
    }

    /**
     * Hotspot3 gap 7: C2 trusts final instance fields only in a few JDK classes, records and hidden classes, and folds
     * them only for a constant object; anywhere else a final is a plain load. Read through an escaped {@code this}, it
     * is kept in a register like any other, so a spin on it can hang (HotSpot 21 on x86_64 does). Before, a final was
     * never hoisted.
     */
    @Test
    void aFinalReadThroughAnEscapedThisIsHoistedLikeAnyField() {
        for (Compiled m : HOTSPOT) {
            LibRuns.finds(m.on(litmus("Spin_finalEscaped")).timeLimit(Duration.ofSeconds(10)).stepLimit(STUCK_STEPS), CompilerTest::stuck, 2000, "final spin under " + m);
        }
        for (MemoryModel m : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.X86_64, MemoryModel.ARM64}) {
            LibRuns.assertOnly("1", 60, litmus("Spin_finalEscaped").memoryModel(m).timeLimit(Duration.ofSeconds(10)));
        }
    }

    @Test
    void withoutTheCompilerX86KeepsPlainStoresInOrder() {
        assertFalse(LibRuns.outcomes(litmus("MP").memoryModel(MemoryModel.X86_64), 100).contains("1 0"));
    }

    /** Hotspot gap 1: jcstress records MP's {@code 1 0} on x86_64 ({@code BasicJMM_06_Causality.PlainReads}). */
    @Test
    void theCompilerCanReorderPlainStoresEvenOnX86() {
        LibRuns.finds(litmus("MP").memoryModel(MemoryModel.X86_64).compilerReorderings(), "1 0"::equals, 2000, "compiled MP on x86");
        for (String test : new String[] {"MP_volatile", "MP_releaseAcquire", "MP_fences"}) {
            assertFalse(LibRuns.outcomes(litmus(test).memoryModel(MemoryModel.X86_64).compilerReorderings(), 300).contains("1 0"), test);
        }
    }

    /** The presets are the hardware models with the compiler layer: what a production JVM does. */
    @Test
    void theHotSpotPresetsAreTheHardwareWithTheCompiler() {
        LibRuns.finds(HOTSPOT_X86.on(litmus("MP")), "1 0"::equals, 2000, "MP on HotSpot x86");
        LibRuns.finds(HOTSPOT_ARM.on(litmus("MP")), "1 0"::equals, 2000, "MP on HotSpot ARM");
        for (Compiled m : HOTSPOT) {
            // The hang is a stall, with the stall report naming the spinning loop.
            Outcome hang = LibRuns.finds(m.on(litmus("Spin")).timeLimit(Duration.ofSeconds(10)).stepLimit(STUCK_STEPS), CompilerTest::stuck, 2000, "Spin on " + m);
            assertTrue(hang.kind() == Outcome.Kind.STEP_LIMIT || hang.kind() == Outcome.Kind.TIME_LIMIT, hang.label());
            assertTrue(hang.stall() != null && hang.stall().contains("lambda$Spin$"), String.valueOf(hang.stall()));
        }
        for (Compiled m : HOTSPOT) {
            assertFalse(LibRuns.outcomes(m.on(litmus("MP_volatile")), 300).contains("1 0"), m.toString());
            assertThrows(IllegalArgumentException.class, () -> m.on(litmus("MP")).incoherentPlainReads().run(Oracle.usual()));
        }
        assertEquals(MemoryModel.X86_64, MemoryModel.named("x86-64"));
        assertEquals(MemoryModel.X86_64, MemoryModel.named("x86_64"));
        assertEquals(MemoryModel.ARM64, MemoryModel.named("arm64"));
    }

    /**
     * jcstress {@code AdvancedJMM_01}: two adjacent {@code synchronized} blocks on one monitor, coarsened into one, so
     * the writes inside are reordered and volatile reads see the second without the first. Four departures deep (the
     * coarsening, the stores' order, the reader between the two stores reaching memory), so found by random runs.
     */
    @Test
    void adjacentSynchronizedBlocksAreCoarsenedOnceCompiled() {
        for (Compiled m : HOTSPOT) {
            LibRuns.finds(m.on(litmus("MP_lockedWriterVolatileReader")), "1 0"::equals, 30_000, "coarsened blocks under " + m); // Under HOTSPOT_X86 one run in some 4,000.
        }
        assertFalse(LibRuns.outcomes(litmus("MP_lockedWriterVolatileReader").memoryModel(MemoryModel.X86_64), 300).contains("1 0"));
    }

    /**
     * Hotspot3 gap 4: C2 coarsens across what it can move into a lock region (plain accesses, local work; a
     * jcstress-style probe on HotSpot 21, x86_64, shows {@code 1 0} with a plain store between the blocks), and the
     * blocks of a loop's iterations once it unrolls them; never across a volatile access or a call it doesn't inline.
     */
    @Test
    void synchronizedBlocksAreCoarsenedAcrossPlainAccessesAndInLoops() {
        for (String test : new String[] {"MP_lockedWriterPlainBetween", "MP_lockedWriterLoop"}) {
            coarsenedOnX86(test);
            LibRuns.finds(HOTSPOT_ARM.on(litmus(test)), "1 0"::equals, 20000, test + " under " + HOTSPOT_ARM); // ~200 runs
        }
        for (Compiled m : HOTSPOT) {
            for (String test : new String[] {"MP_lockedWriterVolatileBetween", "MP_lockedWriterCallBetween"}) {
                assertFalse(LibRuns.outcomes(m.on(litmus(test)), 1000).contains("1 0"), test + " under " + m);
            }
        }
        for (String test : new String[] {"MP_lockedWriterPlainBetween", "MP_lockedWriterLoop"}) {
            assertFalse(LibRuns.outcomes(litmus(test).memoryModel(MemoryModel.X86_64), 300).contains("1 0"), test);
        }
    }

    @Test
    void compilerReorderingsAreRefusedUnderSc() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> litmus("MP").compilerReorderings().run(Oracle.usual()));
        assertTrue(e.getMessage().contains("compilerReorderings()"), e.getMessage());
    }

    @Test
    void cachedReadsStayCoherent() {
        for (Scenario s : new Scenario[] {litmus("CoRR").hoistedReads(), litmus("CoRR").memoryModel(MemoryModel.X86_64).hoistedReads(),
                litmus("CoRR").memoryModel(MemoryModel.JMM).hoistedReads(), litmus("CoRR").memoryModel(MemoryModel.JMM).dependencyOrdering().hoistedReads(), litmus("CoRR").memoryModel(MemoryModel.ARM64).hoistedReads()}) {
            assertFalse(LibRuns.outcomes(s, 100).contains("1 0"), s.settings.memoryModel.toString());
        }
    }

    @Test
    void correctProgramsStayCorrect() {
        ConcurrencyBugsTest.correct()
                .filter(a -> Set.of("BoundedBuffer", "TreiberStack", "MpscArrayQueue").contains(((Class<?>) a.get()[0]).getSimpleName()))
                .forEach(a -> {
                    Object[] r = a.get();
                    Scenario s = ConcurrencyBugsTest.scenario((Class<?>) r[0], (String) r[1], (String) r[3]).hoistedReads();
                    assertEquals(Set.of(r[2]), LibRuns.outcomes(s, 30), r[0] + " under the JMM");
                    assertEquals(Set.of(r[2]), LibRuns.outcomes(s.memoryModel(MemoryModel.X86_64), 30), r[0] + " under TSO");
                    assertEquals(Set.of(r[2]), LibRuns.outcomes(ConcurrencyBugsTest.scenario((Class<?>) r[0], (String) r[1], (String) r[3])
                            .memoryModel(MemoryModel.X86_64).compilerReorderings(), 30), r[0] + " under TSO, compiled");
                    assertEquals(Set.of(r[2]), LibRuns.outcomes(s.memoryModel(MemoryModel.ARM64), 30), r[0] + " under ARM");
                });
    }
}
