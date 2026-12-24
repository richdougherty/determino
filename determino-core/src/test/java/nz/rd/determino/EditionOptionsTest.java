package nz.rd.determino;

import static nz.rd.determino.Option.BUSY_TIME;
import static nz.rd.determino.Option.COMPILER_REORDERINGS;
import static nz.rd.determino.Option.DEPENDENCY_ORDERING;
import static nz.rd.determino.Option.DIRECTORY_SYNC;
import static nz.rd.determino.Option.HOISTED_READS;
import static nz.rd.determino.Option.LOAD_BUFFERING;
import static nz.rd.determino.Option.LOAD_SCHEDULING;
import static nz.rd.determino.Option.LOCK_COARSENING;
import static nz.rd.determino.Option.LOCK_ELISION;
import static nz.rd.determino.Option.PRECISE_GC;
import static nz.rd.determino.Option.SHORT_LIVED_LOCALS;
import static nz.rd.determino.Option.SPURIOUS_CAS_FAILURES;
import static nz.rd.determino.Option.SPURIOUS_WAKEUPS;
import static nz.rd.determino.Option.STORE_SCHEDULING;
import static nz.rd.determino.Option.STRICT_STALLS;
import static nz.rd.determino.Option.UNALIGNED_TEARING;
import static nz.rd.determino.Option.WORD_TEARING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.litmus.Litmus;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** {@link Edition}: what each constant turns on under each model, how explicit options win, and how it is described. */
class EditionOptionsTest {
    private static Scenario mp() {
        return Scenario.of(Litmus.class, "MP");
    }

    /** What was the HOTSPOT_X86 preset: x86_64 with the compiler layer and load buffering. */
    private static Scenario hotspotX86(Scenario s) {
        return s.memoryModel(MemoryModel.X86_64).compilerReorderings().loadBuffering();
    }

    private static final Set<Option<?>> LAYER = Set.<Option<?>>of(COMPILER_REORDERINGS, HOISTED_READS, LOAD_BUFFERING, SPURIOUS_WAKEUPS,
            UNALIGNED_TEARING, BUSY_TIME);
    private static final Set<Option<?>> MORE = Set.<Option<?>>of(DIRECTORY_SYNC,
            PRECISE_GC, SHORT_LIVED_LOCALS);

    private static Set<Option<?>> of(Set<Option<?>> base, Option<?>... more) {
        Set<Option<?>> s = new java.util.HashSet<>();
        s.addAll(base);
        s.addAll(java.util.List.of(more));
        return s;
    }

    /**
     * {@link Edition#options} is the constant's whole table row: the compiler layer's parts each model has
     * (stores scheduled under x86_64 only, loads under x86_64 and AArch64, locks under every model with the layer) and,
     * under the JMM, dependency ordering. The old HOTSPOT_X86 and HOTSPOT_ARM rows are X86_64's and ARM64's
     * ({@link #theLayerComesWithItsParts}).
     */
    @Test
    void eachProfileTurnsOnWhatEachModelTakes() {
        Map<MemoryModel, Set<Option<?>>> typical = Map.of(
                MemoryModel.SEQUENTIAL, Set.<Option<?>>of(HOISTED_READS, SPURIOUS_CAS_FAILURES, SPURIOUS_WAKEUPS, UNALIGNED_TEARING, BUSY_TIME), // No layer, no LB under SEQUENTIAL.
                MemoryModel.X86_64, of(LAYER, STORE_SCHEDULING, LOAD_SCHEDULING, LOCK_ELISION, LOCK_COARSENING), // x86: no spurious CAS failures.
                MemoryModel.JMM, of(LAYER, SPURIOUS_CAS_FAILURES, LOCK_ELISION, LOCK_COARSENING, DEPENDENCY_ORDERING),
                MemoryModel.ARM64, of(LAYER, SPURIOUS_CAS_FAILURES, LOAD_SCHEDULING, LOCK_ELISION, LOCK_COARSENING),
                MemoryModel.ARM32, of(LAYER, SPURIOUS_CAS_FAILURES, LOCK_ELISION, LOCK_COARSENING),
                MemoryModel.POWER, of(LAYER, SPURIOUS_CAS_FAILURES, LOCK_ELISION, LOCK_COARSENING));
        Map<MemoryModel, Set<Option<?>>> maximal = Map.of(
                MemoryModel.SEQUENTIAL, of(of(typical.get(MemoryModel.SEQUENTIAL), WORD_TEARING), MORE.toArray(Option[]::new)),
                MemoryModel.X86_64, of(typical.get(MemoryModel.X86_64), MORE.toArray(Option[]::new)),
                MemoryModel.JMM, of(of(typical.get(MemoryModel.JMM), WORD_TEARING), MORE.toArray(Option[]::new)),
                MemoryModel.ARM64, of(typical.get(MemoryModel.ARM64), MORE.toArray(Option[]::new)), // AArch64 never tears.
                MemoryModel.ARM32, of(of(typical.get(MemoryModel.ARM32), WORD_TEARING), MORE.toArray(Option[]::new)),
                MemoryModel.POWER, of(typical.get(MemoryModel.POWER), MORE.toArray(Option[]::new))); // 64-bit: no tearing.
        assertEquals(EnumSet.allOf(MemoryModel.class), typical.keySet());
        for (MemoryModel m : typical.keySet()) {
            assertEquals(Set.of(), Edition.E2026_12_MINIMAL.options(m), m.name());
            assertEquals(typical.get(m), Edition.E2026_12_TYPICAL.options(m), "2026-12-typical " + m);
            assertEquals(maximal.get(m), Edition.E2026_12_MAXIMAL.options(m), "2026-12-maximal " + m);
            // Never the JMM's letter, nor a reporting policy: stall recovery stays on in every edition.
            assertFalse(Edition.E2026_12_MAXIMAL.options(m).contains(Option.INCOHERENT_PLAIN_READS));
            assertFalse(Edition.E2026_12_MAXIMAL.options(m).contains(STRICT_STALLS));
            // Each runs: nothing it turns on is refused.
            Scenario s = mp().memoryModel(m).edition(Edition.E2026_12_MAXIMAL);
            s.check();
            mp().memoryModel(m).edition(Edition.E2026_12_TYPICAL).check();
            for (Option<?> w : Edition.E2026_12_MAXIMAL.options(m)) {
                assertTrue(w.on(s.program, s.settings), m + " " + w);
            }
        }
    }

    @Test
    void theLayerComesWithItsParts() {
        // X86_64 with 2026-12-typical is HOTSPOT_X86's machine (the layer, its parts and load buffering), plus what 2026-12-typical adds
        // outside the machine: spurious wakeups, unaligned tearing, busy time.
        Scenario tso = mp().memoryModel(MemoryModel.X86_64).edition(Edition.E2026_12_TYPICAL);
        Scenario hotspot = hotspotX86(mp());
        for (Option<?> w : Option.values()) {
            if (w.onOff() && w != SPURIOUS_WAKEUPS && w != UNALIGNED_TEARING && w != BUSY_TIME) {
                assertEquals(w.on(hotspot.program, hotspot.settings), w.on(tso.program, tso.settings), w.text());
            }
        }
        assertTrue(tso.settings.on(Option.STORE_SCHEDULING));
        assertTrue(tso.settings.on(Option.LOCK_ELISION));
    }

    @Test
    void typicalIsTheDefaultAndMinimalChangesNothing() {
        Scenario s = mp();
        assertEquals(Edition.E2026_12_TYPICAL, s.settings.edition);
        assertEquals(Edition.E2026_12_TYPICAL, Edition.LATEST);
        for (MemoryModel m : MemoryModel.values()) {
            Scenario plain = mp().memoryModel(m), faithful = mp().memoryModel(m).edition(Edition.E2026_12_TYPICAL);
            assertEquals(plain.describe(), faithful.describe());
            // 2026-12-minimal is the model's own defaults: the options as Settings has them before any edition.
            Scenario fast = mp().memoryModel(m).edition(Edition.E2026_12_MINIMAL);
            Settings bare = Settings.defaults().toBuilder().memoryModel(m).build(); // No edition applied: 2026-12-minimal's base.
            for (Option<?> w : Option.values()) {
                if (w.onOff()) {
                    assertEquals(w.on(plain.program, plain.settings), w.on(faithful.program, faithful.settings), m + " " + w);
                    assertEquals(w.on(fast.program, bare), w.on(fast.program, fast.settings), m + " " + w);
                }
            }
        }
        // Back to 2026-12-minimal from 2026-12-maximal: as never set.
        Scenario back = mp().edition(Edition.E2026_12_MAXIMAL).edition(Edition.E2026_12_MINIMAL);
        assertEquals("SEQUENTIAL 2026-12-minimal", back.describe());
        assertEquals(mp().program.rewriting.surrogates(), back.program.rewriting.surrogates());
        assertFalse(back.program.rewriting.collected());
        assertFalse(back.program.rewriting.lastUse());
        assertEquals(-1.0, back.settings.machine.gc());
    }

    /**
     * Program-level options are applied with the edition, from the table under the model then in force: the order
     * of edition() and memoryModel() doesn't matter only while every table has the same program-level options under
     * every model. A new constant that doesn't would fail here.
     */
    @Test
    void theOrderOfEditionAndModelDoesNotMatter() {
        for (Edition a : Edition.values()) {
            for (MemoryModel m : MemoryModel.values()) {
                assertEquals(mp().edition(a).memoryModel(m).describe(), mp().memoryModel(m).edition(a).describe(), a + " " + m);
            }
        }
    }

    @Test
    void anExplicitOptionWinsInEitherOrder() {
        Scenario after = mp().memoryModel(MemoryModel.ARM64).edition(Edition.E2026_12_TYPICAL).loadBuffering(false);
        Scenario before = mp().loadBuffering(false).edition(Edition.E2026_12_TYPICAL).memoryModel(MemoryModel.ARM64);
        for (Scenario s : new Scenario[] {after, before}) {
            assertFalse(s.settings.on(LOAD_BUFFERING));
            assertTrue(s.settings.on(SPURIOUS_WAKEUPS));
            assertEquals("ARM64 2026-12-typical loadBuffering=false", s.describe());
        }
        // The model set after the edition: the edition follows it.
        assertTrue(mp().edition(Edition.E2026_12_TYPICAL).memoryModel(MemoryModel.X86_64).settings.on(COMPILER_REORDERINGS));
        assertFalse(mp().edition(Edition.E2026_12_TYPICAL).memoryModel(MemoryModel.X86_64).settings.on(SPURIOUS_CAS_FAILURES));
        // Kept with the program: the same classes either way. steps=NONE takes a class of the edition's out: the host's.
        Scenario a = mp().edition(Edition.E2026_12_MAXIMAL).with(Option.STEPS, "java.util.HashMap", Treatment.Steps.NONE).preciseGc(false);
        Scenario b = mp().with(Option.STEPS, "java.util.HashMap", Treatment.Steps.NONE).preciseGc(false).edition(Edition.E2026_12_MAXIMAL);
        assertEquals(a.program.rewriting.surrogates(), b.program.rewriting.surrogates());
        assertFalse(a.program.rewriting.surrogates().contains("java.util.HashMap"));
        assertTrue(a.program.rewriting.surrogates().contains("java.lang.StringBuilder"));
        assertFalse(a.program.rewriting.collected());
        assertFalse(b.program.rewriting.collected());
        assertEquals(a.describe(), b.describe());
        assertEquals("SEQUENTIAL 2026-12-maximal steps(java.util.HashMap)=NONE preciseGc=false shortLivedLocals=false", a.describe());
        // An explicit switch on, where the edition has it on too: nothing to say.
        assertEquals("SEQUENTIAL 2026-12-typical", mp().edition(Edition.E2026_12_TYPICAL).spuriousWakeups().describe());
        // The edition given last is the one in force.
        assertEquals("SEQUENTIAL 2026-12-minimal", mp().edition(Edition.E2026_12_TYPICAL).edition(Edition.E2026_12_MINIMAL).describe());
    }

    @Test
    void jdkClassesGivenByHandOutliveTheProfilesSets() {
        // A class of 2026-12-maximal's sets, given by hand before or after it: 2026-12-minimal takes the edition's out, not that one.
        Scenario before = mp().treat(Treatment.UNDER_TEST, "java.util.HashMap", "java.util.concurrent.*").edition(Edition.E2026_12_MAXIMAL).edition(Edition.E2026_12_MINIMAL);
        Scenario after = mp().edition(Edition.E2026_12_MAXIMAL).treat(Treatment.UNDER_TEST, "java.util.HashMap", "java.util.concurrent.*").edition(Edition.E2026_12_MINIMAL);
        for (Scenario s : new Scenario[] {before, after}) {
            Set<String> inside = new java.util.HashSet<>(Edition.E2026_12_MINIMAL.jdkUnderTest());
            inside.addAll(List.of("java.util.HashMap", "java.util.concurrent.*"));
            assertEquals(inside, Set.copyOf(s.program.rewriting.surrogates()));
            assertEquals("SEQUENTIAL 2026-12-minimal treat(java.util.HashMap)=UNDER_TEST treat(java.util.concurrent.*)=UNDER_TEST", s.describe());
        }
        // Under 2026-12-maximal, both: the edition's and the hand's.
        Scenario both = mp().treat(Treatment.UNDER_TEST, "java.util.HashMap").edition(Edition.E2026_12_MAXIMAL);
        assertTrue(both.program.rewriting.surrogates().containsAll(List.of(JdkGroups.RACY_COLLECTIONS)));
        assertTrue(both.program.rewriting.surrogates().containsAll(List.of(JdkGroups.CONCURRENCY)));
        // A set turned on by hand stays too.
        assertTrue(mp().edition(Edition.E2026_12_MAXIMAL).treat(Treatment.UNDER_TEST, JdkGroups.RACY_TEXT).edition(Edition.E2026_12_MINIMAL).program.rewriting.surrogates().containsAll(List.of(JdkGroups.RACY_TEXT)));
        // Taken out by hand, steps=NONE given later: the last said wins.
        assertFalse(mp().treat(Treatment.UNDER_TEST, "java.util.HashMap").with(Option.STEPS, "java.util.HashMap", Treatment.Steps.NONE).program.rewriting.surrogates().contains("java.util.HashMap"));
    }

    @Test
    void anExplicitOptionTheModelRefusesIsStillRefused() {
        // The edition leaves out what X86_64 refuses ...
        Scenario tso = mp().memoryModel(MemoryModel.X86_64).edition(Edition.E2026_12_MAXIMAL);
        tso.check();
        assertFalse(tso.settings.on(WORD_TEARING));
        // ... but set by its own method, it is refused as ever.
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> tso.wordTearing().check());
        assertTrue(e.getMessage().startsWith("wordTearing() is a 32-bit JVM's"), e.getMessage());
        // The layer off by hand under X86_64: the edition's load buffering goes with it, unless asked for.
        Scenario noLayer = mp().memoryModel(MemoryModel.X86_64).edition(Edition.E2026_12_TYPICAL).compilerReorderings(false);
        noLayer.check();
        assertFalse(noLayer.settings.on(LOAD_BUFFERING));
        assertEquals("X86_64 2026-12-typical compilerReorderings=false", noLayer.describe());
        assertThrows(IllegalArgumentException.class, () -> noLayer.loadBuffering().check());
        // And as ever without an edition.
        assertThrows(IllegalArgumentException.class, () -> mp().loadBuffering().check());
    }

    @Test
    void describeNamesTheProfileThenWhatDiffers() {
        // The edition is always named, the default (2026-12-typical, from the build) too.
        assertEquals("SEQUENTIAL 2026-12-typical", mp().describe());
        assertEquals("SEQUENTIAL 2026-12-typical", mp().edition(Edition.E2026_12_TYPICAL).describe());
        assertEquals("SEQUENTIAL 2026-12-minimal", mp().edition(Edition.E2026_12_MINIMAL).describe());
        assertEquals("X86_64 2026-12-typical", hotspotX86(mp()).edition(Edition.E2026_12_TYPICAL).describe());
        assertEquals("SEQUENTIAL 2026-12-maximal", mp().edition(Edition.E2026_12_MAXIMAL).describe());
        assertEquals("ARM32 2026-12-maximal wordTearing=false strictStalls",
                mp().memoryModel(MemoryModel.ARM32).edition(Edition.E2026_12_MAXIMAL).wordTearing(false).strictStalls().describe());
        // Set without an edition, the same options say themselves.
        assertEquals("X86_64 2026-12-minimal compilerReorderings spuriousWakeups",
                mp().memoryModel(MemoryModel.X86_64).edition(Edition.E2026_12_MINIMAL).compilerReorderings().spuriousWakeups().describe());
        // A schedule carries it.
        Scenario s = mp().memoryModel(MemoryModel.ARM64).edition(Edition.E2026_12_MINIMAL);
        nz.rd.determino.run.Outcome o = s.run(nz.rd.determino.run.Oracle.usual());
        assertEquals("ARM64 2026-12-minimal", o.schedule().options());
        assertTrue(o.schedule().text().contains("# options: ARM64 2026-12-minimal"), o.schedule().text());
    }

    @Test
    void theSystemPropertySetsTheDefault() {
        String before = System.getProperty(Edition.PROPERTY);
        try {
            System.setProperty(Edition.PROPERTY, "2026-12-Minimal");
            assertEquals(Edition.E2026_12_MINIMAL, mp().settings.edition);
            assertEquals("SEQUENTIAL 2026-12-minimal", mp().describe());
            assertEquals("SEQUENTIAL 2026-12-typical", mp().edition(Edition.E2026_12_TYPICAL).describe()); // Set explicitly, the scenario's own wins.
            // What a model takes doesn't depend on it.
            assertFalse(LOAD_BUFFERING.accepts(MemoryModel.X86_64));
            // Those kept with the program too, and taken out again by an explicit 2026-12-minimal.
            System.setProperty(Edition.PROPERTY, "2026-12-maximal");
            assertTrue(mp().program.rewriting.surrogates().contains("java.util.HashMap"));
            assertTrue(mp().program.rewriting.collected());
            assertEquals("SEQUENTIAL 2026-12-maximal", mp().describe());
            assertEquals(Edition.E2026_12_MINIMAL.jdkUnderTest(), mp().edition(Edition.E2026_12_MINIMAL).program.rewriting.surrogates());
            assertEquals("SEQUENTIAL 2026-12-minimal", mp().edition(Edition.E2026_12_MINIMAL).describe());
            System.setProperty(Edition.PROPERTY, "sometimes");
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, EditionOptionsTest::mp);
            assertTrue(e.getMessage().contains("determino.edition=sometimes"), e.getMessage());
        } finally {
            if (before == null) {
                System.clearProperty(Edition.PROPERTY);
            } else {
                System.setProperty(Edition.PROPERTY, before);
            }
        }
        assertEquals(Edition.E2026_12_TYPICAL, mp().settings.edition);
    }

    @Test
    void namedAnyCase() {
        assertEquals(Edition.E2026_12_MAXIMAL, Edition.named("2026-12-MAXIMAL"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Edition.named("most"));
        assertEquals("no edition most: latest, 2026-12-minimal, 2026-12-typical, 2026-12-maximal", e.getMessage());
    }
}
