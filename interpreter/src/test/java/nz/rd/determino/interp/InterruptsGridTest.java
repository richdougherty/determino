package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/** Every wait against an interrupt before it and during it, each cell against the JVM this test runs on. */
class InterruptsGridTest {
    @Test
    void everyWait() throws Throwable {
        same("status", "waits");
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "compared with the host, whose channels end otherwise on Windows; the run's system is a Linux")
    void everyWaitOfAChannel() throws Throwable {
        same("channels");
    }

    private static void same(String... parts) throws Throwable {
        List<String> differ = new ArrayList<>();
        for (String part : parts) {
            String[] real = ((String) probe.grid.Interrupts.run(part)).split("\n");
            Referee referee = new Referee(Platform.sequential(), PlainTest.SOURCE);
            referee.arguments = List.of(part);
            String[] ours = referee.run("probe.grid.Interrupts#run(Ljava/lang/String;)Ljava/lang/Object;", Chooser.FIRST).outcome().split("\n");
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
    void anInterruptIsToldThoughAnotherTookTheMonitorFirst() {
        Referee.Search s = new Referee(Platform.sequential(), PlainTest.SOURCE).search("probe.grid.Interrupts#interruptedAndPastByAnother", 5_000);
        assertTrue(s.exhaustive(), "the search did not end");
        assertEquals(Set.of("java.lang.InterruptedException: null, not interrupted after"), s.outcomes().keySet());
    }

    @Test
    void aJoinAsksForAnInterruptOnlyIfItWaits() {
        Referee.Search s = new Referee(Platform.sequential(), PlainTest.SOURCE).search("probe.grid.Interrupts#interruptedByTheJoined", 5_000);
        assertTrue(s.exhaustive(), "the search did not end");
        assertEquals(Set.of("returned, interrupted after, ended", "java.lang.InterruptedException: null, not interrupted after, alive",
                "java.lang.InterruptedException: null, not interrupted after, ended"), s.outcomes().keySet());
    }
}
