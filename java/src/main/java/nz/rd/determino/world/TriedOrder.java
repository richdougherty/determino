package nz.rd.determino.world;

import java.util.Objects;
import java.util.Optional;

/**
 * A run in which a thread was held right before one of its accesses, while others went on: an entry of {@link TriedRace}.
 *
 * @param thread the name of the thread that was held, or its number if it has none
 * @param place where it was held: {@code before its store at shop.Till.pay:15}; for a lost update {@code between its load at ... and
 *     its store at ...}; for a long or a double on a 32-bit machine also {@code between the two halves of its store at ...}. On ARM and
 *     POWER also {@code defers its store at ...}: no thread is held, but the processor does the store after what follows it; and
 *     {@code loads a stale value (1 store older) at ...}: the load returns what was there before the store.
 * @param others what the others did meanwhile: {@code past the other access}, or {@code until they all wait}
 * @param outcome what the test's function returned; null if it threw, or if the order was not reached
 * @param error what it threw, such as an {@link AssertionError}; null if it returned
 * @param unreached why the order was not reached; empty if it was
 */
public record TriedOrder<O>(String thread, String place, String others, O outcome, Throwable error, Optional<String> unreached) {
    boolean differs(O baseline) {
        return unreached.isEmpty() && (error != null || !Objects.deepEquals(outcome, baseline));
    }

    @Override
    public String toString() {
        String held = place.startsWith("defers") || place.startsWith("loads") ? "" : "held ";
        String end = unreached.map(why -> "not reached: " + why)
                .orElseGet(() -> error != null ? error.toString() : FaultSweep.shown(outcome));
        return thread + " " + held + place + ", the others go " + others + ": " + end;
    }
}
