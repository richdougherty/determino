package nz.rd.determino.world;

import java.util.Locale;

/**
 * One access to a value: an entry of {@link World#accessLog}.
 *
 * @param name the value, such as {@code shop.Till@179784.balance}
 * @param access which thread, what it did, where, and at which step
 * @param loaded what it loaded, as a debugger writes it: {@code 3}, {@code null} or {@code shop.Till@179784}; null for a store
 * @param stored what it stored; null for a load, and for a compare-and-swap that found another value than expected
 * @param isStale whether it loaded another value than the last store before it stored
 */
public record LoggedAccess(String name, Race.Access access, String loaded, String stored, boolean isStale) {
    /** What follows the {@code =} of a value, or null if there is none. */
    static String value(String word) {
        return word.isEmpty() ? null : word.substring(1);
    }

    /** One line, such as {@code 4100  Thread-0  load Counter@179784.without: 0  at Counter.add:9}. */
    @Override
    public String toString() {
        String what = loaded == null ? (stored == null ? "deferred" : stored) : stored == null ? loaded : loaded + " -> " + stored;
        return access.step() + "  " + access.threadName() + "  " + access.op().name().toLowerCase(Locale.ROOT) + " " + name + ": "
                + what + (access.op() == Race.Op.SWAP && stored == null ? ", not swapped" : "") + (isStale ? ", stale" : "")
                + "  at " + access.location();
    }
}
