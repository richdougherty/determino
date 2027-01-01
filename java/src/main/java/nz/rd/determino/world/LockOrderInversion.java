package nz.rd.determino.world;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Threads that acquire the same locks in different orders, which can end in a deadlock: an entry of {@link World#lockOrderInversions}.
 *
 * @param acquisitions one for each thread, each acquiring the lock that the next one holds
 * @param guard a further lock that two of the threads held at the time, which rules out the deadlock
 * @param times how many such inversions there are at the same places in the code, between other locks or threads
 */
public record LockOrderInversion(List<Nested> acquisitions, Optional<String> guard, long times) {
    /**
     * A lock that a thread acquired, or waited for.
     *
     * @param lock the monitor's object, or the lock of {@code java.util.concurrent}, such as {@code shop.Account@4711}
     * @param access which thread, where in the program, and at which step
     * @param stack the calls that acquired it, innermost first, each as {@code shop.Till.pay:15}
     */
    public record Acquisition(String lock, Race.Access access, List<String> stack) {}

    /**
     * A thread that acquired a lock while it held another.
     *
     * @param held the lock that it held
     * @param acquired the lock that it acquired then
     */
    public record Nested(Acquisition held, Acquisition acquired) {
        /** One line, with both locks. */
        @Override
        public String toString() {
            return acquired.access.threadName() + " acquires " + acquired.lock + " at " + acquired.access.location() + " while holding "
                    + held.lock + " from " + held.access.location();
        }
    }

    /** One line, with all threads. */
    @Override
    public String toString() {
        return "lock order inversion, " + guard.map(g -> "guarded by " + g).orElse("potential deadlock")
                + (times > 1 ? " (" + times + " times)" : "") + ": "
                + acquisitions.stream().map(Nested::toString).collect(Collectors.joining("; "));
    }
}
