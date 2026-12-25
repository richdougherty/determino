package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.OS;

/**
 * What the machine has no model of ends the run at once and is named: a program that catches everything doesn't get to
 * catch it, and is never handed an error, a null or a zero that a JVM would not give.
 */
class AbsentTest {
    @Test
    void whatIsNotThereIsNamed() {
        List<String> wrong = new ArrayList<>();
        int same = 0, named = 0;
        for (String thing : probe.life.Absent.ALL.keySet()) {
            Referee referee = new Referee(Platform.sequential(), PlainTest.SOURCE);
            referee.arguments = List.of(thing);
            Referee.Run r = referee.run("probe.life.Absent#run(Ljava/lang/String;)Ljava/lang/Object;", Chooser.FIRST);
            if (r.ending() == Ending.NOT_MODELLED) {
                named++;
                System.out.println(thing + ": " + r.outcome());
                if (r.outcome().length() < "not modelled: ".length() + 8) {
                    wrong.add(thing + ": " + r.outcome());
                }
                continue;
            }
            if (thing.equals("a page of a web server") && OS.WINDOWS.isCurrentOs()) {
                continue; // a refused connection: Windows words it otherwise, and the run's system is a Linux
            }
            String real = (String) probe.life.Absent.run(thing);
            if (r.ending() != Ending.RETURNED || !r.outcome().equals(real)) {
                wrong.add(thing + "\n  real: " + real + "\n  ours: " + r.ending() + " " + r.outcome());
            }
            same++;
        }
        System.out.println(same + " as on a JVM, " + named + " named");
        assertEquals("", String.join("\n", wrong));
    }

    /** What happens at the end of a JVM, and when an object is collected: each outcome of every schedule. */
    @Test
    void endsAndCollections() {
        Map<String, List<String>> expected = Map.of(
            "exit", List.of("not modelled: ending the JVM (System.exit)"),
            "leavesAHook", List.of("not modelled: a shutdown hook (probe/life/Absent"),
            "finalizer", List.of("false", "not modelled: the finalizer of an object that is collected (probe/life/Absent$Closed)"),
            "cleaner", List.of("false", "not modelled: the action of a Cleaner for an object that is collected"),
            "queue", List.of("not modelled: a collected object's reference that wakes a thread in ReferenceQueue.remove", "stuck: [T1 waits for a"), // an unpark (JDK 21's queue has a ReentrantLock) or a notify (a later one's has a monitor)
            "unknownHost", List.of("example.invalid: Name or service not known"));
        expected.forEach((program, outcomes) -> {
            Referee.Search s = new Referee(Platform.sequential(), PlainTest.SOURCE).search("probe.life.Absent#" + program, 1_000);
            List<String> got = new ArrayList<>(new TreeSet<>(s.outcomes().keySet()));
            // A search that met something without a model is not one of every schedule, and names what it met.
            boolean met = got.stream().anyMatch(o -> o.startsWith("not modelled: "));
            assertEquals(!met, s.exhaustive(), program + ": " + s);
            assertEquals(met, s.notModelled() != null, program + ": " + s);
            assertEquals(outcomes.size(), got.size(), program + ": " + got);
            for (int i = 0; i < got.size(); i++) {
                assertTrue(got.get(i).startsWith(outcomes.get(i)), program + ": " + got);
            }
        });
    }
}
