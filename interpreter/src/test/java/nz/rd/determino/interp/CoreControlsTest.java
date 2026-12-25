package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Controls for the out-of-order core (cpu.Core): programs whose outcome sets say whether a dependency through data,
 * through an address or through a branch is kept, and whether one place's writes are seen in one order. Every search
 * here ends, so "never" below is over every schedule the model has, each thread predicting at most one branch.
 */
@Tag("slow")
class CoreControlsTest {
    static final Platform X86 = Platform.hotspot(Arch.X86_64, Tier.C2), ARM = Platform.hotspot(Arch.AARCH64, Tier.C2), POWER = Platform.hotspot(Arch.PPC64, Tier.C2);

    private static Set<String> outcomes(Platform p, String program) {
        return LitmusTest.outcomes(p, "probe.ctl." + program);
    }

    /** A store that runs only if a branch on a load goes one way waits for that load: no value from nowhere. */
    @Test
    void aBranchOnALoadHoldsBackTheStoreBehindIt() {
        for (Platform p : new Platform[] {X86, ARM, POWER}) {
            assertEquals(Set.of("0,0"), outcomes(p, "LBCtrl"), p.toString());
        }
    }

    /** A store whose place comes from a load waits for that load. */
    @Test
    void anAddressFromALoadHoldsBackTheStore() {
        for (Platform p : new Platform[] {X86, ARM, POWER}) {
            assertFalse(outcomes(p, "LBAddr").contains("1,1"), p.toString());
        }
    }

    /** A branch does not order two loads: the second can be made, and finish, on a prediction. Not so on x86-64. */
    @Test
    void aBranchDoesNotOrderTheLoadBehindIt() {
        assertTrue(outcomes(ARM, "MPFenceCtrl").contains("1,0"), "AArch64");
        assertTrue(outcomes(POWER, "MPFenceCtrl").contains("1,0"), "POWER");
        assertFalse(outcomes(X86, "MPFenceCtrl").contains("1,0"), "x86-64");
    }

    /** A load whose place comes from a load is after it. */
    @Test
    void anAddressFromALoadOrdersTheLoadBehindIt() {
        for (Platform p : new Platform[] {X86, ARM, POWER}) {
            assertFalse(outcomes(p, "MPFenceAddr").contains("1,0"), p.toString());
        }
    }

    /** Two loads of one place by one thread do not see its writes go backwards; a thread's load sees its own store. */
    @Test
    void onePlaceHasOneOrder() {
        for (Platform p : new Platform[] {X86, ARM, POWER}) {
            assertFalse(outcomes(p, "CoRR").contains("1,0"), p.toString());
            assertFalse(outcomes(p, "CoWR").contains("read 2 left 1"), p.toString());
        }
    }

    /** Two threads each write two places in opposite orders (2+2W): both first writes can be the last ones only where stores go out of order. */
    @Test
    void storesOfOneThreadReachMemoryOutOfOrderOnlyOnTheWeakOnes() {
        for (Platform p : new Platform[] {X86, ARM, POWER}) {
            Referee referee = new Referee(p, PlainTest.SOURCE);
            referee.states = true; // by sleep sets this one did not end within 100 s on AArch64
            Referee.Search s = referee.search("probe.ctl.TwoPlusTwoW", 60_000);
            assertTrue(s.exhaustive(), p + ": the search reached its bound");
            assertEquals(p != X86, s.outcomes().containsKey("1,1"), p.toString());
        }
    }

    /**
     * The weakest platform (Platform.weakest): what the access modes do not forbid is found, what they forbid is not.
     * Plain: load buffering, two reads of one variable out of order, a long in halves. Volatile: none of them.
     */
    @Test
    void theWeakestPlatformKeepsOnlyTheModes() {
        assertTrue(weakest("probe.LB").contains("1,1"));
        assertTrue(weakest("probe.ctl.CoRR").contains("1,0"));
        assertTrue(weakest("probe.w32.TornLong").contains("torn ffffffff"));
        assertEquals(Set.of("new", "old"), weakest("probe.w32.TornVolatile"));
        assertEquals(Set.of("0,0"), weakest("probe.LBData"));
        assertEquals(Set.of("0,0"), weakest("probe.ctl.LBCtrl"));
        assertFalse(weakest("probe.SBVolatile").contains("0,0"));
        assertFalse(weakest("probe.MPVolatile").contains("1,0"));
        assertFalse(weakest("probe.ctl.CoWR").contains("read 2 left 1"));
    }

    private static Set<String> weakest(String program) {
        Referee referee = new Referee(Platform.weakest(), PlainTest.SOURCE);
        referee.states = true;
        Referee.Search s = referee.search(program, 60_000);
        assertTrue(s.exhaustive(), program + ": the search reached its bound");
        return s.outcomes().keySet();
    }
}
