package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Under the JMM a compiler barrier (an acquire, a volatile read) raises what binds the thread's later plain reads of
 * each location it has read. It must cost what was read since the last barrier, not every location ever read: a
 * thread that reads a field of each of many new objects, with a volatile read between, made each barrier walk them
 * all, so a run grew with the square of its length. Seen as a Netty run under JMM and FAITHFUL (now 2026-12-typical) that took more than
 * 15 minutes, its event loop rescheduling a task (a new object each time) while it shut down.
 */
class BarrierCostTest {
    @Test
    void aBarrierCostsWhatWasReadSinceTheLastOne() {
        for (Edition profile : new Edition[] {Edition.E2026_12_MINIMAL, Edition.E2026_12_TYPICAL}) {
            Scenario s = Scenario.of(examples.cost.FreshObjects.class, "run", COUNT).memoryModel(MemoryModel.JMM).edition(profile);
            costsLittle(s, profile.text());
        }
    }

    /**
     * The same under ARM64 with the compiler layer: each barrier copied the thread's coherence map, every location it
     * had seen, to record what binds later reads. Seen as AtomicsTest's array subclass test taking 163 s (16,384
     * elements set, each set a barrier). Now the barrier keeps only what plain reads have seen since the last one.
     */
    @Test
    void anArmBarrierCostsWhatWasReadSinceTheLastOne() {
        Scenario s = Scenario.of(examples.cost.FreshObjects.class, "run", COUNT).memoryModel(MemoryModel.ARM64)
                .edition(Edition.E2026_12_TYPICAL);
        costsLittle(s, "ARM64");
    }

    /**
     * A full fence costs what was read, written and fenced since the thread's last one: it passed on every location's
     * latest write, and took every location's. Seen as an actor system's start that took over four minutes under JMM (11 s
     * under X86_64): the parser of its configuration reads a character at a time, and the JDK's reader locks for each.
     */
    @Test
    @Tag("reproducer")
    void aFullFenceCostsWhatHappenedSinceTheLastOne() {
        costsLittle(Scenario.of(examples.cost.FreshObjects.class, "fenced", COUNT).memoryModel(MemoryModel.JMM), "full fences");
    }

    /** Within the bound at the first try, the second or the third: the first may share the machine with other classes. */
    private static void costsLittle(Scenario s, String what) {
        long least = Long.MAX_VALUE;
        for (int i = 0; i < 3 && least >= BOUND_MS; i++) {
            long start = System.nanoTime();
            Outcome o = s.run(Oracle.usual());
            long ms = (System.nanoTime() - start) / 1_000_000;
            System.out.println("BarrierCostTest " + what + ": " + o.label() + " in " + ms + " ms, " + o.steps() + " steps");
            assertEquals("sum=" + (long) COUNT * (COUNT - 1) / 2, o.label(), what);
            least = Math.min(least, ms);
        }
        assertTrue(least < BOUND_MS, what + ": " + least + " ms");
    }

    static final int COUNT = 20_000;
    /** Over twice the cost with the fix (0.5 to 1.7 s here), well under the cost without it (9 to 10 s). */
    static final long BOUND_MS = 4_000;
}
