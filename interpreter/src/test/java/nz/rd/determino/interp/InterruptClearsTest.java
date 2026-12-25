package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import org.junit.jupiter.api.Test;

/**
 * A sleep, a wait or a join that an interrupt ends clears the interrupt status as a step that others can see. The
 * clearing was once done inside a step that had offered something else (the monitor, nothing, or the write before
 * it), and a search then never let another thread read the status between the waiter's last write and the clearing.
 */
class InterruptClearsTest {
    @Test
    void theStatusIsSeenBeforeAWaitClearsIt() {
        for (String wait : List.of("sleeps", "waits", "joins", "woken")) {
            for (Platform p : List.of(Platform.sequential(), Platform.hotspot(Arch.X86_64, Tier.C2))) {
                Referee.Search s = new Referee(p, PlainTest.SOURCE).search("probe.left.InterruptClears#" + wait, 2_000);
                assertEquals(true, s.exhaustive(), wait + " " + p + ": " + s);
                for (String outcome : List.of("1 interrupted 1", "1 interrupted 2", "1 not 1", "1 not 2", "2 not 2", "0 interrupted 0")) {
                    assertEquals(true, s.outcomes().containsKey(outcome), wait + " " + p + ": " + outcome + " in " + s);
                }
                // Interrupted by the asker before it asks: not interrupted only once the wait has cleared it.
                assertEquals(!wait.equals("woken"), s.outcomes().containsKey("0 not 0"), wait + " " + p + ": " + s);
                assertEquals(true, s.outcomes().containsKey("0 not 1"), wait + " " + p + ": " + s);
            }
        }
    }
}
