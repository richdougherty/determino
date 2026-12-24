package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.adversarial.AtomicIncrementExact;
import examples.adversarial.AtomicReadsCoherent;
import examples.adversarial.DekkerPlain;
import examples.adversarial.DekkerVolatile;
import examples.adversarial.FinalFieldEscapedThis;
import examples.adversarial.FinalFieldPublication;
import examples.adversarial.FinalFieldPublicationTransitive;
import examples.adversarial.IndependentReadsIndependentWrites;
import examples.adversarial.JoinHappensBefore;
import examples.adversarial.LoadBufferingComputed;
import examples.adversarial.LoadBufferingConstants;
import examples.adversarial.LongWordWhole;
import examples.adversarial.MessagePassingArray;
import examples.adversarial.MessagePassingPlain;
import examples.adversarial.MessagePassingReleaseAcquire;
import examples.adversarial.MessagePassingVolatile;
import examples.adversarial.PublicationThroughReference;
import examples.adversarial.ReadBeforeOwnWrite;
import examples.adversarial.ReadReadCoherence;
import examples.adversarial.ReadReadCoherenceAliased;
import examples.adversarial.StartHappensBefore;
import examples.adversarial.StoreBufferingPlain;
import examples.adversarial.StoreBufferingReleaseAcquire;
import examples.adversarial.StoreBufferingVolatile;
import examples.adversarial.StoreStoreBeforeReader;
import examples.adversarial.TwoPlusTwoWrites;
import examples.adversarial.VolatileIncrementLost;
import examples.adversarial.WriteToReadCausality;
import examples.adversarial.WriteToReadCausalityIndependent;
import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;
import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Search;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * Litmus programs ({@code examples.adversarial}) written independently of {@code examples/litmus} and
 * {@link LitmusTest}, each searched exhaustively and compared with the outcome sets the architectures (x86-64's
 * TSO, ARMv8, ARMv7) and the JMM give. A second pair of eyes on the
 * same theory: where the two disagree, one of them is wrong. Each test says why its cells are what they are.
 *
 * <p>The models under the {@link Edition#E2026_12_MINIMAL} edition are the hardware's (and the JMM's) alone;
 * under the {@link Edition#E2026_12_TYPICAL} edition, what the README recommends, the compiler layer is on.
 *
 * <p>About 13 seconds: the bound-2 cells are ~7,000 runs over all; IRIW and WRC are bounded with {@code until}.
 */
class AdversarialLitmusTest {
    private static final int MAX_RUNS = 150_000;

    private enum Combo {
        SEQUENTIAL(MemoryModel.SEQUENTIAL, Edition.E2026_12_MINIMAL),
        X86_64(MemoryModel.X86_64, Edition.E2026_12_MINIMAL),
        ARM64(MemoryModel.ARM64, Edition.E2026_12_MINIMAL),
        ARM32(MemoryModel.ARM32, Edition.E2026_12_MINIMAL),
        JMM(MemoryModel.JMM, Edition.E2026_12_MINIMAL),
        X86_64_TYPICAL(MemoryModel.X86_64, Edition.E2026_12_TYPICAL),
        ARM64_TYPICAL(MemoryModel.ARM64, Edition.E2026_12_TYPICAL),
        JMM_TYPICAL(MemoryModel.JMM, Edition.E2026_12_TYPICAL);

        final MemoryModel model;
        final Edition edition;

        Combo(MemoryModel model, Edition edition) {
            this.model = model;
            this.edition = edition;
        }
    }

    private static final Set<Combo> ALL = EnumSet.allOf(Combo.class);
    /** Every model that reorders plain stores and loads: ARM64, ARM32, the JMM, and (with the compiler layer) x86-64. */
    private static final Set<Combo> ANY_WEAK =
            EnumSet.of(Combo.ARM64, Combo.ARM32, Combo.JMM, Combo.X86_64_TYPICAL, Combo.ARM64_TYPICAL, Combo.JMM_TYPICAL);

    private static Set<String> set(String... outcomes) {
        return Set.of(outcomes);
    }

    private static Search search(Class<?> test, Combo combo, int bound) {
        return Scenario.main(test).memoryModel(combo.model).edition(combo.edition).search().bound(bound).maxRuns(MAX_RUNS);
    }

    /** Every outcome within {@code bound}, the search complete: an exact set is asserted against it. */
    private static Set<String> outcomes(Class<?> test, Combo combo, int bound) {
        SearchResult r = search(test, combo, bound).run();
        assertTrue(r.complete(), () -> test.getSimpleName() + " under " + combo + " took more than " + MAX_RUNS + " runs");
        return r.outcomes().keySet();
    }

    /** Whether some run within {@code bound} gives {@code weak}: the search stops at the first that does. */
    private static boolean gives(Class<?> test, Combo combo, int bound, String weak) {
        SearchResult r = search(test, combo, bound).until(o -> o.label().equals(weak)).run();
        return r.sought().isPresent();
    }

    private static void neverGives(Class<?> test, String weak, int bound, Combo... combos) {
        for (Combo c : combos) {
            assertFalse(outcomes(test, c, bound).contains(weak), test.getSimpleName() + " under " + c + " gives " + weak);
        }
    }

    private static void givesSomewhere(Class<?> test, String weak, int bound, Combo... combos) {
        for (Combo c : combos) {
            assertTrue(gives(test, c, bound, weak), test.getSimpleName() + " under " + c + " never gives " + weak + " within " + bound);
        }
    }

    private static void expect(Class<?> test, int bound, Set<String> expected, Combo... combos) {
        for (Combo c : combos) {
            assertEquals(expected, outcomes(test, c, bound), test.getSimpleName() + " under " + c);
        }
    }

    private static void expect(Class<?> test, int bound, Set<String> expected, Set<Combo> combos) {
        expect(test, bound, expected, combos.toArray(Combo[]::new));
    }

    // ---- message passing: the writer's two stores, the reader's two loads ----

    @Test
    void messagePassingOnPlainFields() {
        Set<String> sc = set("0 0", "0 1", "1 1");
        Set<String> weak = set("0 0", "0 1", "1 0", "1 1");
        // 1 0 needs the writer's stores to reorder (ARM, the JMM; C2's store scheduling) or the reader's loads to
        // read ahead (C2): TSO with program order keeps both in order.
        expect(MessagePassingPlain.class, 2, sc, Combo.SEQUENTIAL, Combo.X86_64);
        expect(MessagePassingPlain.class, 2, weak, ANY_WEAK);
        expect(MessagePassingArray.class, 2, sc, Combo.SEQUENTIAL, Combo.X86_64);
        expect(MessagePassingArray.class, 2, weak, ANY_WEAK);
    }

    @Test
    void messagePassingWithPublication() {
        // Volatile, release/acquire, a release-published reference read through, and a final field: happens-before
        // on every model, and the JMM's final-field semantics (JLS 17.5), so 1 0 never.
        for (Combo c : ALL) {
            assertEquals(set("0 0", "0 1", "1 1"), outcomes(MessagePassingVolatile.class, c, 2), c.toString());
            assertEquals(set("0 0", "0 1", "1 1"), outcomes(MessagePassingReleaseAcquire.class, c, 2), c.toString());
            assertEquals(set("0 -1", "1 42"), outcomes(PublicationThroughReference.class, c, 2), c.toString());
            assertEquals(set("0 -1", "1 42"), outcomes(FinalFieldPublication.class, c, 2), c.toString());
            assertEquals(set("0 -1", "1 42"), outcomes(FinalFieldPublicationTransitive.class, c, 2), c.toString());
        }
        // A reference that escaped in the constructor guarantees nothing (17.5.1): the reader may come between the
        // escape and the write of the field, so the default may be read, whatever the model.
        for (Combo c : ALL) {
            assertEquals(set("0 -1", "1 0", "1 42"), outcomes(FinalFieldEscapedThis.class, c, 2), c.toString());
        }
    }

    @Test
    void storeBuffering() {
        Set<String> sc = set("0 1", "1 0", "1 1");
        Set<String> weak = set("0 0", "0 1", "1 0", "1 1");
        // 0 0 is the store→load reordering every TSO CPU makes; volatiles are SC; release and acquire don't order
        // store→load on x86 or under the JMM. ARMv8's LDAR after STLR is ordered (RCsc), but HotSpot makes a DMB and an STR
        // of a setRelease (an M4 showed 0 0). ARMv7 has no LDAR: its dmb-based release/acquire leaves the pair unbarriered.
        // Both in 3 departures.
        expect(StoreBufferingPlain.class, 2, sc, Combo.SEQUENTIAL);
        expect(StoreBufferingPlain.class, 2, weak, ALL.stream().filter(c -> c != Combo.SEQUENTIAL).collect(Collectors.toSet()));
        expect(StoreBufferingVolatile.class, 2, sc, ALL);
        expect(StoreBufferingReleaseAcquire.class, 3, sc, Combo.SEQUENTIAL);
        expect(StoreBufferingReleaseAcquire.class, 3, weak, ALL.stream().filter(c -> c != Combo.SEQUENTIAL).collect(Collectors.toSet()));
    }

    @Test
    void storeStoreReorderingSeenByAReader() {
        // The writer's two stores seen out of order by another thread: TSO keeps stores in order; ARM and the JMM
        // don't, nor does C2's store scheduling.
        expect(StoreStoreBeforeReader.class, 2, set("0 0", "0 1", "1 1"), Combo.SEQUENTIAL, Combo.X86_64);
        expect(StoreStoreBeforeReader.class, 2, set("0 0", "0 1", "1 0", "1 1"), ANY_WEAK);
    }

    @Test
    void coherence() {
        Set<String> seq = set("0 0", "0 2", "1 1", "1 2", "2 2");
        // 2 1 (an older value after a newer) is forbidden everywhere. 0 1 needs the reader between the two writes:
        // under SC three departures, under TSO two (a store still in its buffer).
        Set<String> tso = set("0 0", "0 1", "0 2", "1 1", "1 2", "2 2");
        expect(ReadReadCoherence.class, 2, seq, Combo.SEQUENTIAL);
        expect(ReadReadCoherence.class, 2, tso, ALL.stream().filter(c -> c != Combo.SEQUENTIAL).collect(Collectors.toSet()));
        // Two references to one object: the JMM's letter has no coherence for plain reads, and C2 can't prove p and
        // q the same object, so each may read at its own time: all nine.
        Set<String> all = set("0 0", "0 1", "0 2", "1 0", "1 1", "1 2", "2 0", "2 1", "2 2");
        expect(ReadReadCoherenceAliased.class, 2, seq, Combo.SEQUENTIAL);
        expect(ReadReadCoherenceAliased.class, 2, tso, Combo.X86_64, Combo.ARM64, Combo.ARM32);
        expect(ReadReadCoherenceAliased.class, 2, all, Combo.JMM, Combo.X86_64_TYPICAL, Combo.ARM64_TYPICAL, Combo.JMM_TYPICAL);
        // A read never sees its own thread's later write.
        expect(ReadBeforeOwnWrite.class, 2, set("0", "1"), ALL);
        // An atomic's reads are coherent everywhere. 0 1 (between the two writes) is two departures where a read
        // may be stale (ARM, and x86-64 with C2's load scheduling), three where it may not.
        expect(AtomicReadsCoherent.class, 2, seq, Combo.SEQUENTIAL, Combo.X86_64, Combo.JMM, Combo.JMM_TYPICAL);
        expect(AtomicReadsCoherent.class, 2, tso, Combo.X86_64_TYPICAL, Combo.ARM64, Combo.ARM32, Combo.ARM64_TYPICAL);
    }

    @Test
    void loadBufferingAndThinAir() {
        Set<String> sc = set("0 0", "0 1", "1 0");
        Set<String> weak = set("0 0", "0 1", "1 0", "1 1");
        // 1 1 with constant stores is a load buffered before a store: the models give it only with loadBuffering()
        // which the typical edition turns on as C2's load scheduling. Without
        // the option, no model here gives it, TSO's least of all.
        expect(LoadBufferingConstants.class, 2, sc, Combo.SEQUENTIAL, Combo.X86_64, Combo.ARM64, Combo.ARM32, Combo.JMM);
        expect(LoadBufferingConstants.class, 2, weak, Combo.X86_64_TYPICAL, Combo.ARM64_TYPICAL, Combo.JMM_TYPICAL);
        // 1 1 where each store is computed from the other thread's read would be out of thin air: nowhere, ever.
        expect(LoadBufferingComputed.class, 2, sc, ALL);
    }

    @Test
    void writesOutOfOrder() {
        // Each thread's first write overwritten by the other's, and its second not: a cycle in the coherence
        // order, which TSO and SC can't have and ARM, ARMv7 and the JMM can.
        Set<String> sc = set("1 2", "2 1", "2 2");
        Set<String> weak = set("1 1", "1 2", "2 1", "2 2");
        expect(TwoPlusTwoWrites.class, 2, sc, Combo.SEQUENTIAL, Combo.X86_64, Combo.X86_64_TYPICAL);
        expect(TwoPlusTwoWrites.class, 2, weak, Combo.ARM64, Combo.ARM32, Combo.JMM, Combo.ARM64_TYPICAL, Combo.JMM_TYPICAL);
    }

    @Test
    void independentReadsOfIndependentWrites() {
        String weak = "1 0 1 0";
        // Two readers disagreeing about two writers: not multi-copy-atomic ARMv7... nor ARMv8 at the hardware's
        // letter, which allows IRIW; TSO is multi-copy atomic and forbids it.
        givesSomewhere(IndependentReadsIndependentWrites.class, weak, 4, Combo.ARM64, Combo.ARM32, Combo.JMM, Combo.ARM64_TYPICAL, Combo.JMM_TYPICAL);
        // C2's load scheduling lets a production x86-64 JVM show it too.
        givesSomewhere(IndependentReadsIndependentWrites.class, weak, 4, Combo.X86_64_TYPICAL);
        neverGives(IndependentReadsIndependentWrites.class, weak, 3, Combo.SEQUENTIAL, Combo.X86_64);
    }

    @Test
    void writeToReadCausality() {
        String weak = "1 1 0";
        // A third thread sees the middle thread's write but not the one the middle thread read: the reader's two
        // loads reorder, on ARM, ARMv7 and under the JMM; TSO's don't. Whether the middle write depends on its
        // read makes no difference without a fence in the reader (compare LitmusTest's WRC_control, which has one).
        givesSomewhere(WriteToReadCausality.class, weak, 4, Combo.ARM64, Combo.ARM32, Combo.JMM, Combo.ARM64_TYPICAL, Combo.JMM_TYPICAL);
        givesSomewhere(WriteToReadCausalityIndependent.class, weak, 4, Combo.ARM64, Combo.ARM32, Combo.JMM);
        neverGives(WriteToReadCausality.class, weak, 4, Combo.SEQUENTIAL, Combo.X86_64);
        neverGives(WriteToReadCausalityIndependent.class, weak, 4, Combo.SEQUENTIAL, Combo.X86_64);
    }

    // ---- what every JVM promises, whatever the model ----

    @Test
    void threadStartAndJoinHappenBefore() {
        expect(StartHappensBefore.class, 2, set("1"), ALL);
        expect(JoinHappensBefore.class, 2, set("1"), ALL);
    }

    @Test
    void mutualExclusionWithVolatileFlags() {
        // Dekker's flags volatile: SC for volatiles, so never both in the critical section. Plain: TSO lets both in.
        expect(DekkerVolatile.class, 2, set("0", "1"), ALL);
        expect(DekkerPlain.class, 2, set("0", "1"), Combo.SEQUENTIAL);
        expect(DekkerPlain.class, 2, set("0", "1", "2"), ALL.stream().filter(c -> c != Combo.SEQUENTIAL).collect(Collectors.toSet()));
    }

    @Test
    void increments() {
        // c++ on a volatile is a read and a write, not an atomic step: updates are lost on every model. The atomic's
        // read-modify-write is one step everywhere.
        expect(VolatileIncrementLost.class, 2, set("2", "3", "4"), ALL);
        expect(AtomicIncrementExact.class, 2, set("4"), ALL);
    }

    @Test
    void aLongIsNeverTornOnA64BitModel() {
        // 64-bit HotSpot writes a long whole; wordTearing() is refused under X86_64 and ARM64 and off elsewhere here.
        expect(LongWordWhole.class, 2, set("ffffffff", "ffffffffffffffff"), ALL);
    }
}
