package nz.rd.determino.world;

import java.util.Objects;
import java.util.Optional;

/**
 * A run with one fault, and what it came to: an entry of a {@link FaultSweep}.
 *
 * @param where the call with the fault, or the call before which the power failed; empty for a power cut at the end of the run
 * @param fault the fault, such as {@code ENOSPC}, or what the disk kept after a power cut
 * @param outcome what the test's function returned; null if it threw
 * @param error what it threw, such as an {@link AssertionError}; null if it returned
 */
public record FaultRun<O>(Optional<Syscall> where, String fault, O outcome, Throwable error) {
    boolean differs(O baseline) {
        return error != null || !Objects.deepEquals(outcome, baseline);
    }

    @Override
    public String toString() {
        String what = where.map(Syscall::toString).orElse("at the end") + (fault.isEmpty() ? "" : ", " + fault);
        return what + ": " + (error != null ? error : FaultSweep.shown(outcome));
    }
}
