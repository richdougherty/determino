package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Test;

/**
 * The stack (jit.StackUse): how deep a program gets before StackOverflowError is a sum of bytes against a limit, so
 * the same in every run. probe.stack.Deep gives the depth on the main thread, on a thread with a 256 KB stack, and on
 * the main thread again.
 */
class StackDepthTest {
    private static int[] depths(Platform p, Chooser chooser) {
        Referee referee = new Referee(p, PlainTest.SOURCE);
        referee.compile = "never";
        referee.predictions = 0;
        String outcome = referee.run("probe.stack.Deep", chooser).outcome();
        System.out.println(p + ": " + outcome);
        return java.util.Arrays.stream(outcome.split(",")).mapToInt(Integer::parseInt).toArray();
    }

    @Test
    void theDepthIsTheSameInEveryRunAndSmallerOnASmallStack() {
        Platform p = Platform.hotspot(Arch.X86_64, Tier.C2);
        // compile "never": a random chooser may otherwise make a choice for the compiler that this run then can't keep (no run).
        int[] one = depths(p, Chooser.FIRST), two = depths(p, Chooser.random(7));
        assertEquals(java.util.Arrays.toString(one), java.util.Arrays.toString(two));
        assertTrue(one[1] > 0 && one[1] < one[0], "the small stack: " + one[1] + " against " + one[0]);
        // One tier for every frame: the second time on the same thread is as the first.
        assertEquals(one[0], one[2]);
        // The placeholders were chosen to give the one known number: about 59,000 on a 1 MB stack once compiled.
        assertTrue(one[0] > 58_000 && one[0] < 60_000, "depth " + one[0]);
    }

    /** A frame costs by its tier: with the placeholder numbers the interpreter's are the largest. */
    @Test
    void theDepthDependsOnTheTier() {
        int interpreter = depths(Platform.hotspot(Arch.X86_64, Tier.INTERPRETER), Chooser.FIRST)[0];
        int c1 = depths(Platform.hotspot(Arch.X86_64, Tier.C1), Chooser.FIRST)[0];
        int c2 = depths(Platform.hotspot(Arch.X86_64, Tier.C2), Chooser.FIRST)[0];
        assertTrue(interpreter < c1 && c1 < c2, interpreter + ", " + c1 + ", " + c2);
    }
}
