package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Test;

/**
 * Grids in place of cases: every way something begins against what must hold
 * when it does, as one program with a line for each cell, run on the JVM this test runs on and on the machine. One
 * thread at a time, so the real JVM gives one answer and any difference is a fault of the machine's.
 */
class GridTest {
    @Test
    void everyWayAMethodBegins() throws Throwable {
        String real = (String) probe.grid.Begins.run();
        System.out.println(real);
        for (Platform p : new Platform[] {Platform.sequential(), Platform.hotspot(Arch.X86_64, Tier.C2), Platform.hotspot(Arch.AARCH64, Tier.C1)}) {
            Referee.Run r = new Referee(p, PlainTest.SOURCE).run("probe.grid.Begins", Chooser.FIRST);
            assertEquals(real, r.outcome(), "on " + p);
        }
    }

    /** Every way a monitor is let go, a wait ends and a thread ends. */
    @Test
    void everyWayAMonitorAWaitAndAThreadEnd() throws Throwable {
        String real = (String) probe.grid.Ends.run();
        System.out.println(real);
        for (Platform p : new Platform[] {Platform.sequential(), Platform.hotspot(Arch.X86_64, Tier.C2), Platform.hotspot(Arch.AARCH64, Tier.C1)}) {
            Referee.Run r = new Referee(p, PlainTest.SOURCE).run("probe.grid.Ends", Chooser.FIRST);
            assertEquals(real, r.outcome(), "on " + p);
        }
    }

    /** The grid's threads were to give one answer, and one cell had two, the second seen once on a real machine. The search finds both. */
    @Test
    void anInterruptedJoinHasTwoAnswers() {
        Referee.Search s = new Referee(Platform.sequential(), PlainTest.SOURCE).search("probe.grid.Ends#joinedInterrupted", 1_000);
        assertEquals(java.util.Set.of("returned", "InterruptedException"), s.outcomes().keySet());
    }

    /**
     * Every arithmetic, shift, comparison and conversion instruction at the edges of each type, and the library's
     * intrinsics on the same values. 24,683 lines; the first that differs is given.
     */
    @Test
    void everyArithmeticInstructionAtTheEdges() {
        for (String part : new String[] {"ints", "longs", "floats", "doubles", "library"}) {
            String[] real = ((String) probe.grid.Numbers.run(part)).split("\n");
            Referee referee = new Referee(Platform.sequential(), PlainTest.SOURCE);
            referee.arguments = java.util.List.of(part);
            String[] ours = referee.run("probe.grid.Numbers#run(Ljava/lang/String;)Ljava/lang/Object;", Chooser.FIRST).outcome().split("\n");
            System.out.println(part + ": " + real.length + " lines");
            for (int i = 0; i < Math.min(real.length, ours.length); i++) {
                assertEquals(real[i], ours[i], part + ", line " + i);
            }
            assertEquals(real.length, ours.length, part + ": " + ours[ours.length - 1]);
        }
    }

    /** Casts, arrays and their copies, what a Class says of itself, strings and switches, the ways an exception travels. */
    @Test
    void castsArraysClassesStringsAndExceptions() {
        java.util.List<String> differ = new java.util.ArrayList<>();
        for (String part : new String[] {"casts", "arrays", "classes", "strings", "exceptions"}) {
            String[] real = ((String) probe.grid.Objects.run(part)).split("\n");
            Referee referee = new Referee(Platform.sequential(), PlainTest.SOURCE);
            referee.arguments = java.util.List.of(part);
            String[] ours = referee.run("probe.grid.Objects#run(Ljava/lang/String;)Ljava/lang/Object;", Chooser.FIRST).outcome().split("\n");
            System.out.println(part + ": " + real.length + " lines");
            for (int i = 0; i < Math.max(real.length, ours.length); i++) {
                String r = i < real.length ? real[i] : "(no line)";
                String o = i < ours.length ? ours[i] : "(no line)";
                if (!r.equals(o)) {
                    differ.add(part + " " + i + "\n  real: " + r + "\n  ours: " + o);
                }
            }
        }
        assertEquals("", String.join("\n", differ));
    }
}
