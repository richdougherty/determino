package nz.rd.determino.world;

import java.util.Locale;

/**
 * Two accesses to one value from two threads that nothing orders, at least one of them a store: an entry of
 * {@link World#races}. With {@link RaceOptions#exclusiveCalls}, also two calls.
 *
 * @param name the value, such as {@code shop.Till.balance} or {@code java.util.ArrayList@449896.size}
 * @param first the access that came first in this run
 * @param second the other one
 * @param times how often accesses at these two places raced
 */
public record Race(String name, Access first, Access second, long times) {
    /** What an access does: {@code SWAP} is a compare-and-swap, {@code CALL} a call of a method of {@link RaceOptions#exclusiveCalls}. */
    public enum Op { LOAD, STORE, SWAP, CALL, OPEN, ACQUIRE, NOTIFY, SIGNAL, WRITE }

    /**
     * One of the two accesses.
     *
     * @param thread the thread
     * @param threadName its name at that time
     * @param op what it did
     * @param location where the thread stood, such as {@code shop.Till.pay:15}; in a method of the JDK also the program's line that
     *     called it, as {@code java.util.ArrayList.add:483 from shop.Till.pay:15}
     * @param step the world's step count at that step
     */
    public record Access(EmulatedThread thread, String threadName, Op op, String location, long step) {
        @Override
        public String toString() {
            return op.name().toLowerCase(Locale.ROOT) + " by " + (threadName.isEmpty() ? thread.id() : threadName) + " at " + location
                    + ", step " + step;
        }
    }

    @Override
    public String toString() {
        return name + ": " + first + "; " + second;
    }
}
