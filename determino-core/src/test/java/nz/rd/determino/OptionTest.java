package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.litmus.Litmus;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** {@link Option}: one table of the options, their forms, what each model accepts and has by default. */
@Tag("reproducer")
class OptionTest {
    private static Scenario mp() {
        return Scenario.of(Litmus.class, "MP");
    }

    /** {@link #mp} under 2026-12-minimal: the models' own options, for checks of what a model has or refuses without an edition. */
    private static Scenario bare() {
        return mp().edition(Edition.E2026_12_MINIMAL);
    }

    /** What was the HOTSPOT_X86 preset: x86_64 with the compiler layer and load buffering. */
    private static Scenario hotspotX86(Scenario s) {
        return s.memoryModel(MemoryModel.X86_64).compilerReorderings().loadBuffering();
    }

    /** What was the HOTSPOT_ARM preset: AArch64 with the compiler layer and load buffering. */
    private static Scenario hotspotArm(Scenario s) {
        return s.memoryModel(MemoryModel.ARM64).compilerReorderings().loadBuffering();
    }

    private static Set<String> methods(Class<?> c, java.util.function.Predicate<Method> which) {
        return Arrays.stream(c.getDeclaredMethods()).filter(m -> Modifier.isPublic(m.getModifiers()) && which.test(m)).map(Method::getName)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    @Test
    void everyOptionAndEveryOnOffOptionIsInTheTable() {
        Set<String> all = methods(Sandbox.class, m -> true);
        all.addAll(methods(Cluster.class, m -> true));
        Set<String> onOff = methods(Sandbox.class, m -> m.getParameterCount() == 1 && m.getParameterTypes()[0] == boolean.class);
        Set<String> noArgs = methods(Sandbox.class, m -> m.getParameterCount() == 0);
        for (Option<?> w : Option.values()) {
            // The treatment options are set together, by treat(Treatment, scopes), or one at a time by with(option,
            // scope, value): no method each.
            assertTrue(all.contains(w.treatment() ? "treat" : w.text()), w + ": no such option");
            assertEquals(w, Option.named(w.text()));
            assertEquals(w, Option.named(w.text().toUpperCase(java.util.Locale.ROOT)), "any case");
            if (w.onOff()) {
                assertTrue(onOff.contains(w.text()) && noArgs.contains(w.text()), w + ": needs " + w + "() and " + w + "(boolean)");
            }
        }
        Set<String> scopedOnOff = methods(Sandbox.class, m -> m.getParameterCount() == 1 && m.getParameterTypes()[0] == String.class);
        scopedOnOff.retainAll(onOff);
        // Every on/off option is in the table: of the whole run, or per scope with name(scope) too.
        Set<String> table = Arrays.stream(Option.values()).filter(w -> w.onOff() || w.matched() != Option.Matched.RUN && scopedOnOff.contains(w.text()))
                .map(Option::text).collect(Collectors.toCollection(TreeSet::new));
        assertEquals(table, onOff);
        for (Option<?> w : Option.values()) {
            if (scopedOnOff.contains(w.text())) {
                assertTrue(w.matched() != Option.Matched.RUN && onOff.contains(w.text()) && noArgs.contains(w.text()),
                        w + ": a setting per scope that is on or off has " + w + "(), " + w + "(boolean) and " + w + "(scope)");
            }
        }
        // No negative forms: off is name(false).
        assertEquals(Set.of(), all.stream().filter(n -> n.matches("no[A-Z].*")).collect(Collectors.toSet()));
    }

    @Test
    void eachOnOffOptionIsUnsetOnOrOff() {
        // The layer on (the old HOTSPOT_X86 preset), load buffering unset: on, as the edition (2026-12-typical) has it.
        Scenario s = mp().memoryModel(MemoryModel.X86_64).compilerReorderings();
        assertTrue(s.settings.on(Option.LOAD_BUFFERING)); // Unset: the edition's.
        assertFalse(s.loadBuffering(false).settings.on(Option.LOAD_BUFFERING));
        assertTrue(s.loadBuffering(false).loadBuffering().settings.on(Option.LOAD_BUFFERING)); // The last one set wins.
        assertEquals(Boolean.FALSE, s.loadBuffering(false).settings.rules.user(Option.LOAD_BUFFERING));
        assertEquals(null, s.settings.rules.user(Option.LOAD_BUFFERING));
        // Set off, it stays off under another model; unset, it follows the model.
        assertFalse(mp().loadBuffering(false).memoryModel(MemoryModel.ARM64).compilerReorderings().settings.on(Option.LOAD_BUFFERING));
        assertTrue(mp().memoryModel(MemoryModel.ARM64).compilerReorderings().settings.on(Option.LOAD_BUFFERING));
        // Every on/off switch by its own method, both ways, and by name.
        for (Option<?> w : Option.values()) {
            if (!w.onOff()) {
                continue;
            }
            Scenario on = w.set(hotspotX86(mp()), true);
            Scenario off = Option.without(hotspotX86(mp()), w.text());
            assertTrue(w.on(on.program, on.settings), w + " on");
            assertFalse(w.on(off.program, off.settings), w + " off");
            Scenario named = Option.with(hotspotX86(mp()), w.text() + "=false");
            assertEquals(off.describe(), named.describe(), w.toString());
        }
    }

    /**
     * Unset, each on/off switch is as each model has it: on only where the table says, never where it would be refused.
     * Under 2026-12-minimal, the model's own options; what 2026-12-typical adds per model is EditionOptionsTest's. The old
     * HOTSPOT_X86 and HOTSPOT_ARM presets are their CPUs with the layer and load buffering set on.
     */
    @Test
    void theModelDecidesWhatIsUnset() {
        Set<Option<?>> layer = Set.<Option<?>>of(Option.COMPILER_REORDERINGS, Option.HOISTED_READS, Option.LOCK_ELISION, Option.LOCK_COARSENING,
                Option.LOAD_BUFFERING, Option.LOAD_SCHEDULING);
        Set<Option<?>> always = Set.<Option<?>>of(Option.SHUTDOWN_HOOKS, Option.SPIN_HEURISTIC);
        record Case(String name, Scenario s, Set<Option<?>> expected) {}
        List<Case> cases = new java.util.ArrayList<>();
        for (MemoryModel m : MemoryModel.values()) {
            cases.add(new Case(m.toString(), bare().memoryModel(m), new java.util.HashSet<>(always)));
        }
        Set<Option<?>> x86 = new java.util.HashSet<>(always);
        x86.addAll(layer);
        x86.add(Option.STORE_SCHEDULING);
        cases.add(new Case("HOTSPOT_X86", hotspotX86(bare()), x86));
        Set<Option<?>> arm = new java.util.HashSet<>(always);
        arm.addAll(layer); // Not store scheduling: ARM's model reorders stores already.
        cases.add(new Case("HOTSPOT_ARM", hotspotArm(bare()), arm));
        for (Case c : cases) {
            Scenario s = c.s();
            Set<Option<?>> on = new java.util.HashSet<>();
            for (Option<?> w : Option.values()) {
                if (w.onOff() && w.on(s.program, s.settings)) {
                    on.add(w);
                }
            }
            assertEquals(c.expected(), on, c.name());
            s.check(); // Never refused.
        }
        // The layer by hand: its parts with it, load buffering not.
        Scenario tso = bare().memoryModel(MemoryModel.X86_64).compilerReorderings();
        assertTrue(tso.settings.on(Option.STORE_SCHEDULING) && tso.settings.on(Option.HOISTED_READS));
        assertFalse(tso.settings.on(Option.LOAD_BUFFERING));
        // The layer off where the defaults have it on (2026-12-typical under X86_64, the old HOTSPOT_X86 preset) takes
        // its parts and load buffering with it. (2026-12-typical names hoistedReads on its own, as under SEQUENTIAL,
        // so it stays on.)
        Scenario none = mp().edition(Edition.E2026_12_TYPICAL).memoryModel(MemoryModel.X86_64).compilerReorderings(false);
        assertFalse(none.settings.on(Option.STORE_SCHEDULING) || none.settings.on(Option.LOAD_SCHEDULING) || none.settings.on(Option.LOAD_BUFFERING));
        assertTrue(none.settings.on(Option.HOISTED_READS));
        none.check();
        assertEquals("X86_64 2026-12-typical compilerReorderings=false", none.describe()); // The rest as they are with the layer off.
    }

    @Test
    void whatEachModelAccepts() {
        assertEquals(EnumSet.of(MemoryModel.JMM, MemoryModel.ARM64, MemoryModel.ARM32, MemoryModel.POWER), accepting(Option.LOAD_BUFFERING));
        assertEquals(EnumSet.of(MemoryModel.JMM), accepting(Option.INCOHERENT_PLAIN_READS));
        assertEquals(EnumSet.complementOf(EnumSet.of(MemoryModel.SEQUENTIAL)), accepting(Option.COMPILER_REORDERINGS));
        assertEquals(EnumSet.of(MemoryModel.SEQUENTIAL, MemoryModel.JMM, MemoryModel.ARM32), accepting(Option.WORD_TEARING));
        // The layer's parts: only where the layer is on by default (under no model, without an edition), and the model
        // has what they reorder.
        assertEquals(EnumSet.noneOf(MemoryModel.class), accepting(Option.STORE_SCHEDULING));
        assertEquals(EnumSet.noneOf(MemoryModel.class), accepting(Option.LOAD_SCHEDULING));
        assertEquals(EnumSet.noneOf(MemoryModel.class), accepting(Option.LOCK_ELISION));
        assertEquals(EnumSet.allOf(MemoryModel.class), accepting(Option.HOISTED_READS));
        assertEquals(EnumSet.allOf(MemoryModel.class), accepting(Option.PROCESSORS));
        // The old presets HOTSPOT_X86 and HOTSPOT_ARM: x86_64 and AArch64 with the layer (and load buffering) on.
        assertEquals(EnumSet.of(MemoryModel.X86_64, MemoryModel.ARM64), acceptingWithTheLayer(Option.LOAD_BUFFERING));
        assertEquals(EnumSet.noneOf(MemoryModel.class), acceptingWithTheLayer(Option.WORD_TEARING));
        assertEquals(EnumSet.of(MemoryModel.X86_64), acceptingWithTheLayer(Option.STORE_SCHEDULING));
        assertEquals(EnumSet.of(MemoryModel.X86_64, MemoryModel.ARM64), acceptingWithTheLayer(Option.LOAD_SCHEDULING));
        assertEquals(EnumSet.of(MemoryModel.X86_64, MemoryModel.ARM64), acceptingWithTheLayer(Option.LOCK_ELISION));
        // The old JMM_DEPENDENCIES: the JMM with dependency ordering takes what the JMM takes.
        for (Option<?> w : List.of(Option.LOAD_BUFFERING, Option.INCOHERENT_PLAIN_READS, Option.COMPILER_REORDERINGS, Option.WORD_TEARING,
                Option.HOISTED_READS, Option.PROCESSORS)) {
            if (w.onOff()) {
                w.set(bare().memoryModel(MemoryModel.JMM).dependencyOrdering(), true).check();
            }
        }
    }

    /** Of x86_64 and AArch64, the CPUs under the old HOTSPOT presets: those where {@code w} on isn't refused with the layer on. */
    private static Set<MemoryModel> acceptingWithTheLayer(Option<?> w) {
        Set<MemoryModel> m = EnumSet.noneOf(MemoryModel.class);
        for (MemoryModel model : List.of(MemoryModel.X86_64, MemoryModel.ARM64)) {
            try {
                w.set(bare().memoryModel(model).compilerReorderings(), true).check();
                m.add(model);
            } catch (IllegalArgumentException e) {
                // Refused.
            }
        }
        return m;
    }

    /** The parts of the compiler layer that mean nothing without it require it; the rest stand alone. */
    @Test
    void whatEachOptionRequires() {
        Set<Option<?>> requiring = new java.util.HashSet<>();
        for (Option<?> w : Option.values()) {
            if (w.requires() != null) {
                assertEquals(Option.COMPILER_REORDERINGS, w.requires(), w.text());
                requiring.add(w);
            }
        }
        assertEquals(Set.<Option<?>>of(Option.STORE_SCHEDULING, Option.LOAD_SCHEDULING, Option.LOCK_ELISION, Option.LOCK_COARSENING), requiring);
        // Off, a part is never refused, with the layer or without.
        bare().memoryModel(MemoryModel.X86_64).lockElision(false).check();
    }

    /** What each pattern is matched against comes from the setting's facet where it has one. */
    @Test
    void whatEachPatternIsMatchedAgainst() {
        assertEquals(Option.Matched.OBJECT_CLASS, Option.DEPENDENCY_ORDERING.matched());
        assertEquals(Option.Matched.DECLARING_CLASS, Option.MEMORY_MODEL.matched());
        assertEquals(Option.Matched.CODE, Option.UNSTEPPED_ARRAYS.matched());
        assertEquals(Option.Matched.CODE, Option.PENDING_LOADS.matched());
        assertEquals(Option.Matched.CLASS, Option.STEPS.matched());
        assertEquals(Option.Matched.LOOP, Option.SPIN_LOOP.matched());
        assertEquals(Option.Matched.LOOP, Option.WORKING_LOOP.matched());
        assertEquals(Option.Matched.METHOD, Option.SPIN_WAITS.matched());
        assertEquals(Option.Matched.METHOD, Option.FAULT_POINT.matched());
        assertEquals(Option.Matched.THREAD, Option.FAULTS.matched());
        assertEquals(Option.Matched.THREAD, Option.INTERRUPTS.matched());
        assertEquals(Option.Matched.RUN, Option.STEP_LIMIT.matched());
    }

    /** reset(w) unsets an option: x(false) sets a setting per scope's root only, reset clears its scopes too. */
    @Test
    void resetUnsetsAnOptionAndEveryScopeOfOne() {
        Scenario jmm = bare().memoryModel(MemoryModel.JMM);
        Scenario scoped = jmm.dependencyOrdering().dependencyOrdering("org.jctools.**");
        assertEquals("JMM 2026-12-minimal dependencyOrdering(org.jctools.**)", scoped.dependencyOrdering(false).describe());
        assertEquals("JMM 2026-12-minimal", scoped.reset(Option.DEPENDENCY_ORDERING).describe());
        assertEquals("JMM 2026-12-minimal", jmm.unsteppedArrays("pkg.*").memoryModel("**", MemoryModel.SEQUENTIAL).reset(Option.UNSTEPPED_ARRAYS)
                .reset(Option.MEMORY_MODEL).memoryModel(MemoryModel.JMM).describe());
        assertEquals("JMM 2026-12-minimal", jmm.busyTime().reset(Option.BUSY_TIME).describe());
        assertEquals("X86_64 2026-12-minimal loadBuffering compilerReorderings", hotspotX86(bare()).lockElision(false).reset(Option.LOCK_ELISION).describe());
        assertThrows(IllegalArgumentException.class, () -> jmm.reset(Option.STEP_LIMIT));
    }

    private static Set<MemoryModel> accepting(Option<?> w) {
        Set<MemoryModel> m = EnumSet.noneOf(MemoryModel.class);
        for (MemoryModel model : MemoryModel.values()) {
            if (w.accepts(model)) {
                m.add(model);
            }
        }
        return m;
    }

    /** Refusals come from the table, in its order, when a run starts; off is never refused. */
    @Test
    void refusalsComeFromTheTable() {
        assertEquals("storeScheduling() is the compiler's order of the stores x86_64 buffers (X86_64); under ARM64 the model reorders"
                + " stores already", refused(hotspotArm(mp()).storeScheduling()));
        assertEquals("lockElision() requires compilerReorderings(), which is off: turn compilerReorderings() on, or use an edition that has it on"
                + " (Edition.E2026_12_TYPICAL)", refused(bare().memoryModel(MemoryModel.X86_64).lockElision())); // 2026-12-typical would turn x86_64's layer on.
        assertEquals("loadBuffering() needs a memory model that allows it (JMM, ARM64, ARM32, POWER, or X86_64 with compilerReorderings()), not X86_64"
                + " without it", refused(hotspotX86(mp()).compilerReorderings(false).loadBuffering()));
        // Two refused: the first in the table's order.
        assertTrue(refused(mp().wordTearing().memoryModel(MemoryModel.X86_64).incoherentPlainReads()).startsWith("incoherentPlainReads()"));
        for (Option<?> w : Option.values()) {
            if (w.onOff()) {
                Option.without(mp(), w.text()).check();
            }
        }
        assertTrue(refused(mp().heapSize(1 << 20).preciseGc(false)).startsWith("heapSize() needs the run's own collector"));
    }

    private static String refused(Scenario s) {
        return assertThrows(IllegalArgumentException.class, () -> s.run(Oracle.usual())).getMessage();
    }

    @Test
    void byNameWithClearErrors() {
        assertEquals("SEQUENTIAL 2026-12-typical processors=4 stepLimit=200 timeLimit=PT0.5S", Option.with(Option.with(Option.with(mp(), "processors=4"), "stepLimit = 200"),
                "timeLimit=500ms").describe());
        assertEquals("SEQUENTIAL 2026-12-typical strictStalls", Option.with(mp(), "strictStalls").describe());
        assertEquals("SEQUENTIAL 2026-12-typical", Option.without(Option.with(mp(), "strictStalls"), "strictStalls").describe());
        // A treatment rule by its preset: scope=PRESET.
        assertEquals("SEQUENTIAL 2026-12-typical treat(java.util.concurrent.*)=UNDER_TEST",
                Option.treat(mp(), "java.util.concurrent.* = under_test").describe());
        assertTrue(message(() -> Option.with(mp(), "loadBufering")).startsWith("no option loadBufering: one of state, steps, ordering, concurrentUse, memoryModel, loadBuffering,"));
        // A treatment option by name: for the run, or a scope's (name(scope)=VALUE).
        assertEquals("SEQUENTIAL 2026-12-typical concurrentUse(examples.Foo)=EXPLORED",
                Option.with(mp(), "concurrentUse(examples.Foo) = explored").describe());
        assertTrue(message(() -> Option.with(mp(), "concurrentUse(examples.Foo)=SOMETIMES"))
                .startsWith("concurrentUse(examples.Foo)=SOMETIMES: "));
        assertEquals("processors takes a value: processors=VALUE", message(() -> Option.with(mp(), "processors")));
        assertEquals("processors takes a value (processors=VALUE), so can't be left out", message(() -> Option.without(mp(), "processors")));
        assertEquals("processors=many: a whole number, not many", message(() -> Option.with(mp(), "processors=many")));
        assertEquals("busyTime is on or off: busyTime, busyTime=true or busyTime=false, not busyTime=yes", message(() -> Option.with(mp(), "busyTime=yes")));
        assertEquals("SEQUENTIAL 2026-12-typical faults=0.5,OUT_OF_MEMORY networkLatency=1ms,5ms diskWriteback=100ms directorySync",
                Option.with(Option.with(Option.with(Option.with(mp(), "faults=0.5,out_of_memory"), "networkLatency=1ms,5ms"), "diskWriteback=100ms"),
                        "directorySync").describe());
        assertTrue(message(() -> Option.with(mp(), "networkPartitions=0.1,1s")).contains("a cluster's option"));
    }

    private static String message(org.junit.jupiter.api.function.Executable e) {
        return assertThrows(IllegalArgumentException.class, e).getMessage();
    }

    /** The compiler layer's parts each turn off, and with them what they make possible. */
    @Test
    void theCompilerLayersPartsTurnOff() {
        Scenario x86 = hotspotX86(mp());
        assertTrue(explored(x86).contains("1 0"));
        // MP's 1 0 comes from store scheduling, load scheduling or load buffering: each alone is enough.
        Scenario none = x86.storeScheduling(false).loadScheduling(false).loadBuffering(false);
        Set<String> withNone = explored(none); // Once: the message is an argument, worked out whether or not it fails.
        assertFalse(withNone.contains("1 0"), withNone.toString());
        for (Scenario one : List.of(none.storeScheduling(), none.loadScheduling(), none.loadBuffering())) {
            assertTrue(explored(one).contains("1 0"), one.describe());
        }
        // Without coarsening, two synchronized blocks keep their stores in order.
        Scenario locked = hotspotX86(Scenario.of(Litmus.class, "MP_lockedWriterVolatileReader"));
        LibRuns.finds(locked, "1 0"::equals, 30_000, "coarsened"); // One run in some 4,000, as in CompilerTest.
        assertFalse(LibRuns.outcomes(locked.lockCoarsening(false), 300).contains("1 0"));
        // Without hoisting, a plain spin ends.
        LibRuns.assertOnly("1", 60, hotspotX86(Scenario.of(Litmus.class, "Spin")).hoistedReads(false)
                .timeLimit(java.time.Duration.ofSeconds(10)));
    }

    /**
     * What an option implies ({@link Option#implies}), resolved where the rewriting and the machine are made, not
     * written into them by the setters: preciseGc gives gc(0) unless a gc is given, shortLivedLocals and a heapSize give
     * preciseGc, and preciseGc(false) by hand takes off what needs it. The edition's own (2026-12-maximal) the same way:
     * there was a flag for the edition's gc(0) before.
     */
    @Test
    void whatAnOptionImpliesIsInForceUnlessSetOff() {
        assertEquals(java.util.Map.of(Option.GC, 0.0), Option.PRECISE_GC.implies());
        assertEquals(java.util.Map.of(Option.PRECISE_GC, true), Option.SHORT_LIVED_LOCALS.implies());
        assertEquals(java.util.Map.of(Option.PRECISE_GC, true), Option.HEAP_SIZE.implies());
        Scenario precise = mp().preciseGc();
        assertEquals(0.0, precise.settings.machineInForce().gc());
        assertEquals("SEQUENTIAL 2026-12-typical preciseGc", precise.describe());
        assertEquals(0.5, precise.gc(0.5).settings.machineInForce().gc());
        Scenario local = mp().shortLivedLocals();
        assertTrue(local.program.rewriting.collected() && local.program.rewriting.lastUse());
        assertEquals("SEQUENTIAL 2026-12-typical shortLivedLocals", local.describe());
        Scenario heap = mp().heapSize(1 << 20);
        assertTrue(heap.program.rewriting.collected());
        assertEquals("SEQUENTIAL 2026-12-typical heapSize=1048576", heap.describe());
        // Off by hand, later: what needs it goes. On again later: the later is in force.
        Scenario off = local.preciseGc(false);
        assertFalse(off.program.rewriting.collected() || off.program.rewriting.lastUse());
        assertEquals(-1.0, off.settings.machineInForce().gc());
        assertEquals("SEQUENTIAL 2026-12-typical", off.describe()); // What is in force: as by default.
        Scenario again = off.shortLivedLocals();
        assertTrue(again.program.rewriting.collected() && again.program.rewriting.lastUse());
        assertTrue(mp().preciseGc(false).heapSize(1 << 20).program.rewriting.collected());
        // The edition's collector, and its gc(0), go with preciseGc(false), whatever the order; a gc given stays.
        Scenario maximal = mp().edition(Edition.E2026_12_MAXIMAL);
        assertEquals(0.0, maximal.settings.machineInForce().gc());
        for (Scenario s : new Scenario[] {maximal.preciseGc(false), mp().preciseGc(false).edition(Edition.E2026_12_MAXIMAL)}) {
            assertFalse(s.program.rewriting.collected());
            assertEquals(-1.0, s.settings.machineInForce().gc());
        }
        assertEquals(0.5, maximal.gc(0.5).preciseGc(false).settings.machineInForce().gc());
    }

    private static Set<String> explored(Scenario s) {
        return s.explore(3, Reduction.NEEDED_DEPARTURES).outcomes().keySet();
    }

    /** Each option whose value is text takes it typed: with(Option, String) was ambiguous with the form for a scope. */
    @Test
    void anOptionOfTextTakesItsValueTyped() {
        Scenario s = Scenario.main(examples.RacyCounter.class).edition(Edition.E2026_12_MINIMAL);
        assertEquals(s.spinLoop("examples.RacyCounter#main").describe(), s.with(Option.SPIN_LOOP, "examples.RacyCounter#main").describe());
        assertEquals(s.workingLoop("examples.RacyCounter#main").describe(), s.with(Option.WORKING_LOOP, "examples.RacyCounter#main").describe());
        assertEquals(s.hoistedReads("com.acme.**").describe(), s.with(Option.HOISTED_READS, "com.acme.**", true).describe());
    }
}
