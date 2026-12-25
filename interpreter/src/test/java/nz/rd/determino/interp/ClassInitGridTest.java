package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Test;

/** A class initialized by two threads: every schedule gives the one answer that a JVM gives. */
class ClassInitGridTest {
    @Test
    void oneAnswerInEverySchedule() throws Throwable {
        List<String> differ = new ArrayList<>();
        for (String program : probe.grid.ClassInit.ONE_ANSWER) {
            Set<String> real = Set.of(String.valueOf(probe.grid.ClassInit.class.getMethod(program).invoke(null)));
            for (Platform p : new Platform[] {Platform.sequential(), Platform.hotspot(Arch.AARCH64, Tier.C2)}) {
                Referee.Search s = new Referee(p, PlainTest.SOURCE).search("probe.grid.ClassInit#" + program, 20_000);
                System.out.println(program + " on " + p + ": " + s);
                if (!s.exhaustive() || !s.outcomes().keySet().equals(real)) {
                    differ.add(program + " on " + p + "\n  real: " + real + "\n  ours: " + s);
                }
            }
        }
        assertEquals("", String.join("\n", differ));
    }

    /** Two classes that need each other: one thread initializes both, whichever comes first, or each has one and waits for the other. */
    @Test
    void classesThatNeedEachOther() {
        for (String program : new String[] {"needEachOther Hen Egg", "needEachOtherLater Fern Spore"}) {
            String[] p = program.split(" ");
            Referee.Search s = new Referee(Platform.sequential(), PlainTest.SOURCE).search("probe.grid.ClassInit#" + p[0], 20_000);
            assertTrue(s.exhaustive(), s.toString());
            assertEquals(3, s.outcomes().size(), s.toString());
            assertTrue(s.outcomes().containsKey("2 1") && s.outcomes().containsKey("1 2"), s.toString());
            assertTrue(s.outcomes().keySet().stream().anyMatch(o -> o.contains("initialization of probe/grid/ClassInit$" + p[1]) && o.contains("initialization of probe/grid/ClassInit$" + p[2])), s.toString());
        }
    }

    @Test
    void anInitializerThatJoinsAUserOfItsClass() {
        Referee.Search s = new Referee(Platform.sequential(), PlainTest.SOURCE).search("probe.grid.ClassInit#joinsAUserOfItself", 20_000);
        assertTrue(s.exhaustive(), s.toString());
        assertEquals(1, s.outcomes().size(), s.toString());
        assertTrue(s.outcomes().keySet().iterator().next().startsWith("stuck"), s.toString());
    }

    @Test
    void whatBeginsAnInitialization() throws Throwable {
        String real = (String) probe.grid.ClassInit.triggers();
        String ours = new Referee(Platform.sequential(), PlainTest.SOURCE).run("probe.grid.ClassInit#triggers", Chooser.FIRST).outcome();
        List<String> differ = new ArrayList<>();
        String[] r = real.split("\n"), o = ours.split("\n");
        for (int i = 0; i < Math.max(r.length, o.length); i++) {
            String a = i < r.length ? r[i] : "(no line)", b = i < o.length ? o[i] : "(no line)";
            if (!a.equals(b)) {
                differ.add("real: " + a + "\n  ours: " + b);
            }
        }
        assertEquals("", String.join("\n", differ));
    }
}
