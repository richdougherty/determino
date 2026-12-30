package nz.rd.determino.world;

import java.util.ArrayList;
import java.util.List;

/**
 * One value, or one object's monitor, that a thread touched: an entry of {@link Accesses#places}.
 *
 * @param address where the value or the object is in the process's memory
 * @param name the place as {@link World#describe} names it, such as {@code Till@4096.balance} or {@code Till.open}
 * @param loads how often the thread loaded the value. A compare-and-set counts as a load and a store.
 * @param stores how often the thread stored to it
 * @param monitor how often the thread used the object's monitor: locked, unlocked, waited, or notified
 * @param first the method and line of the first touch, such as {@code shop.Till.pay:15}; empty if it is not known
 */
public record AccessSummary(long address, String name, long loads, long stores, long monitor, String first) {
    /** In words, such as {@code loads 1, stores 1 from shop.Till.pay:15}. */
    @Override
    public String toString() {
        List<String> did = new ArrayList<>();
        if (loads > 0) {
            did.add("loads " + loads);
        }
        if (stores > 0) {
            did.add("stores " + stores);
        }
        if (monitor > 0) {
            did.add("monitor " + monitor);
        }
        return String.join(", ", did) + (first.isEmpty() ? "" : " from " + first);
    }
}
