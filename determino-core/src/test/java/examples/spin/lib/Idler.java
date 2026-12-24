package examples.spin.lib;

/**
 * An idle strategy that only counts how often it was asked to idle, in a method of its own with no loop in it; and a
 * wait that calls it each time round, as Agrona's callers of {@code NoOpIdleStrategy} do.
 */
public final class Idler {
    private long idles;

    public void idle() {
        idles++;
    }

    public long idles() {
        return idles;
    }

    /** Where to look: the library's own interface (a call through {@code java.util.function.Supplier} is one determino doesn't see into). */
    public interface Look<T> {
        T get();
    }

    /** Waits until {@code value} gives something other than null, idling between looks. */
    public static <T> T await(Look<T> value, Idler idler) {
        T v;
        while ((v = value.get()) == null) {
            idler.idle();
        }
        return v;
    }
}
