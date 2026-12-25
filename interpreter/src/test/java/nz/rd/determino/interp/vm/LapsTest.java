package nz.rd.determino.interp.vm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Whether a thread goes round is asked at every step. */
class LapsTest {
    /** The time doesn't grow with the places it has been at: looking at each of these a million times took minutes. */
    @Test
    void askingIsQuickAfterManyPlaces() {
        GuestThread t = new GuestThread(0, 1);
        for (int pc = 0; pc < 100_000; pc++) {
            t.countLap(new GuestThread.Stood(null, pc));
        }
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            for (int i = 0; i < 1_000_000; i++) {
                assertFalse(t.goesRound(GuestThread.ROUND));
            }
        });
    }

    @Test
    void itIsThePlaceStoodAtMostOftenThatCounts() {
        GuestThread t = new GuestThread(0, 1);
        for (int i = 1; i <= GuestThread.ROUND; i++) {
            assertFalse(t.goesRound(GuestThread.ROUND));
            assertEquals(i, t.countLap(new GuestThread.Stood(null, 7)));
            t.countLap(new GuestThread.Stood(null, 100 + i));
        }
        assertTrue(t.goesRound(GuestThread.ROUND));
        assertFalse(t.goesRound(GuestThread.LONG_ROUND));
        t.forgetLaps();
        assertFalse(t.goesRound(1));
    }
}
