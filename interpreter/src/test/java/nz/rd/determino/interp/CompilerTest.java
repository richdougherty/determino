package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import org.junit.jupiter.api.Test;

/** What a compiler's knowledge changes (jit.Knows): reads of a plain field made once, in straight code and in a loop. */
class CompilerTest {
    private static Set<String> outcomes(Tier tier, String compile, String program) {
        Referee referee = new Referee(Platform.hotspot(Arch.X86_64, tier), PlainTest.SOURCE);
        referee.compile = compile;
        Referee.Search s = referee.search(program, 20_000);
        assertTrue(referee.nothingLeft, program + ": the search reached its bound");
        return s.outcomes().keySet();
    }

    /** As written, two reads in a row can differ; compiled, the second is the first. A run may be either. */
    @Test
    void twoReadsBecomeOne() {
        assertEquals(Set.of("0,0", "0,1", "1,1"), outcomes(Tier.C2, "never", "probe.jit.Twice"));
        assertEquals(Set.of("0,0", "1,1"), outcomes(Tier.C2, "always", "probe.jit.Twice"));
        assertEquals(Set.of("0,0", "1,1"), outcomes(Tier.C1, "always", "probe.jit.Twice"));
        assertEquals(Set.of("0,0", "0,1", "1,1"), outcomes(Tier.C2, "choice", "probe.jit.Twice"));
        assertEquals(Set.of("0,0", "0,1", "1,1"), outcomes(Tier.INTERPRETER, "always", "probe.jit.Twice"));
    }

    /**
     * A thread waiting in a loop for a plain field. As written it always ends. Compiled by C2 the loop reads once,
     * and a thread that read false before the store never ends: the run is cut at the step limit. Searched by states
     * seen, since a loop that never ends has no last schedule but does come back to a state.
     */
    @Test
    void aWaitOnAPlainFieldNeverEndsOnceCompiled() {
        assertEquals(Set.of("ended"), byStates(Tier.C2, "never", "probe.jit.Spin"));
        Set<String> compiled = byStates(Tier.C2, "always", "probe.jit.Spin");
        assertTrue(compiled.contains("ended") && compiled.stream().anyMatch(o -> o.startsWith("cut: the run did not end")), compiled.toString());
        // C1 alone hoists the load too (the spec's evidence/c1-loads).
        assertTrue(byStates(Tier.C1, "always", "probe.jit.Spin").stream().anyMatch(o -> o.startsWith("cut: the run did not end")));
        assertEquals(Set.of("ended"), byStates(Tier.C2, "always", "probe.jit.SpinVolatile"));
    }

    private static Set<String> byStates(Tier tier, String compile, String program) {
        Referee referee = new Referee(Platform.hotspot(Arch.X86_64, tier), PlainTest.SOURCE);
        referee.compile = compile;
        referee.states = true;
        referee.maxSteps = 20_000_000;
        Referee.Search s = referee.search(program, 2_000);
        assertTrue(referee.nothingLeft, program + ": the search reached its bound");
        return s.outcomes().keySet();
    }

    /**
     * Two stores to a plain field in a row: under C2 the first may never be made (E11). A dropped store shows only as
     * something that never happens, so the rule is tested on the compiler's knowledge itself: the store is dropped,
     * and the run stands only if the next thing done to the field is the store that overwrites it.
     */
    @Test
    void aStoreThatIsOverwrittenMayNotBeMade() {
        nz.rd.determino.interp.cpu.Loc.Cell cell = new nz.rd.determino.interp.cpu.Loc.Cell();
        nz.rd.determino.interp.cpu.Loc x = cell.loc();
        java.util.function.Supplier<nz.rd.determino.interp.jit.Knows> c2 = () -> nz.rd.determino.interp.jit.Knows.of(
                Platform.hotspot(Arch.X86_64, Tier.C2), nz.rd.determino.interp.jit.Knows.Use.CHOICE, (kind, n) -> 1);
        nz.rd.determino.interp.jit.Knows knows = c2.get();
        assertTrue(knows.drops(0, x, "m@1", true));
        assertTrue(knows.drops(0, x, "m@2", true)); // overwrites the first, and is itself dropped
        knows.drops(0, x, "m@3", false); // overwrites the second; made, since the method has no further store
        knows.forget(0); // a call: nothing is waiting

        knows = c2.get();
        knows.drops(0, x, "m@1", true);
        nz.rd.determino.interp.jit.Knows read = knows;
        org.junit.jupiter.api.Assertions.assertThrows(nz.rd.determino.interp.cpu.Squashed.class, () -> read.reads(0, x));

        knows = c2.get();
        knows.drops(0, x, "m@1", true);
        nz.rd.determino.interp.jit.Knows call = knows;
        org.junit.jupiter.api.Assertions.assertThrows(nz.rd.determino.interp.cpu.Squashed.class, () -> call.forget(0));

        // C1 drops nothing; and in whole programs the outcome sets stay what they were.
        assertEquals(false, nz.rd.determino.interp.jit.Knows.of(Platform.hotspot(Arch.X86_64, Tier.C1), nz.rd.determino.interp.jit.Knows.Use.CHOICE, (kind, n) -> 1).drops(0, x, "m@1", true));
        assertEquals(Set.of("0", "1", "2"), outcomes(Tier.C2, "choice", "probe.jit.Overwritten"));
        assertEquals(Set.of("0", "1", "2"), outcomes(Tier.C2, "never", "probe.jit.Overwritten"));
    }
}
