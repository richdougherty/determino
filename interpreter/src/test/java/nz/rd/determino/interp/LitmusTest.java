package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Stages (b) and (c): the litmus programs as class files, each searched on each memory. What is expected is what the
 * spec's pages say of the processors (x86-64.md F1, F3-F5; aarch64.md F2, F4, K10-K12) through HotSpot C2's code for
 * plain and volatile fields.
 */
class LitmusTest {
    private static final java.util.Map<String, Set<String>> SEARCHED = new java.util.HashMap<>();

    static final Platform SEQ = Platform.sequential(), X86 = Platform.hotspot(Arch.X86_64, Tier.C2), ARM = Platform.hotspot(Arch.AARCH64, Tier.C2);

    static Set<String> outcomes(Platform p, String program) {
        return SEARCHED.computeIfAbsent(p + " " + program, k -> search(p, program));
    }

    private static Set<String> search(Platform p, String program) {
        Referee referee = new Referee(p, PlainTest.SOURCE);
        Referee.Search s = referee.search(program, 150_000);
        assertTrue(s.exhaustive(), program + " on " + p + ": the search reached its bound");
        return new TreeSet<>(s.outcomes().keySet());
    }

    @Test
    void storeBuffering() {
        assertEquals(Set.of("0,1", "1,0", "1,1"), outcomes(SEQ, "probe.SB"));
        assertEquals(Set.of("0,0", "0,1", "1,0", "1,1"), outcomes(X86, "probe.SB"));
        assertEquals(Set.of("0,0", "0,1", "1,0", "1,1"), outcomes(ARM, "probe.SB"));
        for (Platform p : new Platform[] {SEQ, X86, ARM}) {
            assertEquals(Set.of("0,1", "1,0", "1,1"), outcomes(p, "probe.SBVolatile"), p.toString());
        }
    }

    @Test
    void messagePassing() {
        assertEquals(Set.of("0,0", "0,1", "1,1"), outcomes(SEQ, "probe.MP"));
        assertEquals(Set.of("0,0", "0,1", "1,1"), outcomes(X86, "probe.MP"));
        assertEquals(Set.of("0,0", "0,1", "1,0", "1,1"), outcomes(ARM, "probe.MP"));
        for (Platform p : new Platform[] {SEQ, X86, ARM}) {
            assertEquals(Set.of("0,0", "0,1", "1,1"), outcomes(p, "probe.MPVolatile"), p.toString());
        }
    }

    /** Load buffering needs a store seen before an earlier read of its own thread: on AArch64, a promise (aarch64.md F4, F5). */
    @Test
    void loadBuffering() {
        assertEquals(Set.of("0,0", "0,1", "1,0"), outcomes(SEQ, "probe.LB"));
        assertEquals(Set.of("0,0", "0,1", "1,0"), outcomes(X86, "probe.LB"));
        assertEquals(Set.of("0,0", "0,1", "1,0", "1,1"), outcomes(ARM, "probe.LB"));
        assertEquals(Set.of("0,0", "0,1", "1,0"), outcomes(ARM, "probe.LBVolatile"));
        // Each store is of the value read: 1 would come from nowhere.
        assertEquals(Set.of("0,0"), outcomes(ARM, "probe.LBData"));
    }

    /**
     * A thread's two stores seen out of order (a promise of the second): the best-known AArch64 outcome for Java code.
     * The expected sets are what the spec's own engine (machine.Promising) gives for the same programs.
     */
    @Test
    void storesOutOfOrder() {
        // An object published by a plain store, its field stored before: the reader may see the object and not the field.
        assertEquals(Set.of("-1", "0", "1"), outcomes(ARM, "probe.GuardedPublish"));
        assertEquals(Set.of("-1", "1"), outcomes(X86, "probe.GuardedPublish"));
        // Message passing where the second read's address comes from the first: the reads stay in order, the stores need not.
        assertEquals(Set.of("0,0", "1,0", "1,1"), outcomes(ARM, "probe.AddrMP"));
        assertEquals(Set.of("0,0", "1,1"), outcomes(X86, "probe.AddrMP"));
    }

    /** A hand-over by a volatile field and park is never stuck: a random run once found it stuck, by a fault in the AArch64 table. */
    @Test
    @Tag("slow")
    void handOverByVolatileAndPark() {
        for (Platform p : new Platform[] {X86, ARM}) {
            Referee referee = new Referee(p, PlainTest.SOURCE);
            referee.predictions = 0; // with a predicted branch the search of this one did not end within 90 s
            Referee.Search s = referee.search("probe.PingPong", 150_000);
            assertTrue(s.exhaustive(), p + ": the search reached its bound");
            assertEquals(Set.of("1"), s.outcomes().keySet(), p.toString());
        }
    }

    /** The rule for when a promise is offered must lose nothing: what a search offering promises at every point finds within its bound, the search with the rule found. */
    @Tag("slow")
    @Test
    void theRuleForPromisesLosesNothing() {
        for (String program : new String[] {"probe.LB", "probe.LBData", "probe.AddrMP", "probe.GuardedPublish"}) {
            Set<String> withRule = outcomes(ARM, program);
            Set<String> found;
            System.setProperty("interp.memory", "views"); // the rule is the promise model's: see CoreAgainstViewsTest
            try {
                Referee anywhere = new Referee(ARM, PlainTest.SOURCE);
                anywhere.promiseAnywhere = true;
                found = anywhere.search(program, 15_000).outcomes().keySet();
            } finally {
                System.clearProperty("interp.memory");
            }
            assertTrue(withRule.containsAll(found), program + ": " + found + " not all in " + withRule);
        }
    }

    /** The search's reductions must lose nothing: whatever a random run (every access scheduled) gives, the search gave too. */
    @Tag("slow")
    @Test
    void randomRunsFindNothingTheSearchMissed() {
        for (Platform p : new Platform[] {SEQ, X86, ARM}) {
            for (String program : new String[] {"probe.SB", "probe.MP", "probe.LB", "probe.LBData"}) {
                Set<String> searched = outcomes(p, program);
                // A random run makes no promises (it has no earlier runs to learn them from): this checks the search's other reductions.
                for (long seed = 1; seed <= 100; seed++) {
                    Referee.Run r = new Referee(p, PlainTest.SOURCE).run(program, Chooser.random(seed));
                    assertTrue(r.outcome().equals(Referee.NO_RUN) || searched.contains(r.outcome()), program + " on " + p + ", seed " + seed + ": " + r.outcome() + " not in " + searched);
                }
            }
        }
    }

    /**
     * POWER (power.md F1, F3; the volatile forms through hotspot-ports.md's table). OpenJ9's volatile read is a load
     * and an isync with no branch before it, which orders nothing: message passing's 1,0 through a volatile flag is
     * found there (openj9.md W3).
     */
    @Tag("slow")
    @Test
    void power() {
        for (Tier tier : Tier.values()) {
            Platform p = Platform.hotspot(Arch.PPC64, tier);
            assertEquals(Set.of("0,0", "0,1", "1,0", "1,1"), outcomes(p, "probe.SB"), p.toString());
            assertEquals(Set.of("0,0", "0,1", "1,0", "1,1"), outcomes(p, "probe.MP"), p.toString());
            assertEquals(Set.of("0,1", "1,0", "1,1"), outcomes(p, "probe.SBVolatile"), p.toString());
            assertEquals(Set.of("0,0", "0,1", "1,1"), outcomes(p, "probe.MPVolatile"), p.toString());
        }
        Platform j9 = new Platform(Arch.PPC64, Platform.Vm.OPENJ9, Tier.C2, 21, Platform.Os.LINUX);
        assertEquals(Set.of("0,1", "1,0", "1,1"), outcomes(j9, "probe.SBVolatile"));
        assertEquals(Set.of("0,0", "0,1", "1,0", "1,1"), outcomes(j9, "probe.MPVolatile"));
    }
}
