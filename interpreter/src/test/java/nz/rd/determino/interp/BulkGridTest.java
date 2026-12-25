package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Test;

/** Long sequences of calls on collections, strings and numbers, against the JVM this test runs on. */
class BulkGridTest {
    private static void same(String... parts) throws Exception {
        List<String> differ = new ArrayList<>();
        for (String part : parts) {
            String[] real = ((String) probe.grid.Bulk.run(part)).replace(System.lineSeparator(), "\n").split("\n"); // a pattern's error is told in the host's lines; on both sides, as a text of the grid's has "\r\n" itself
            Referee referee = new Referee(Platform.sequential(), PlainTest.SOURCE);
            referee.arguments = List.of(part);
            String[] ours = referee.run("probe.grid.Bulk#run(Ljava/lang/String;)Ljava/lang/Object;", Chooser.FIRST).outcome().replace(System.lineSeparator(), "\n").split("\n");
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

    @Test
    void collections() throws Exception {
        same("lists", "queues", "maps", "utilities", "streams");
    }

    @Test
    void strings() throws Exception {
        same("strings", "builders", "patterns", "characters");
    }

    @Test
    void bigNumbers() throws Exception {
        same("big");
    }
}
