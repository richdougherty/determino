package nz.rd.determino.interp.vm;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Whether a thread goes round is asked at every step. */
class LapsTest {
    /** The time doesn't grow with the places it has been at: looking at each of these a million times took minutes. */
    @Test
    void askingIsQuickAfterManyPlaces() {
        GuestThread t = new GuestThread(0, 1);
        for (int pc = 0; pc < 100_000; pc++) {
            t.laps.put(new GuestThread.Stood(null, pc, 0), 1);
        }
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            for (int i = 0; i < 1_000_000; i++) {
                assertFalse(Laps.goesRound(t, Laps.ROUND));
            }
        });
    }
}
