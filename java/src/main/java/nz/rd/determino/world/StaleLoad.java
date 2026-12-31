package nz.rd.determino.world;

/**
 * A load that returned an older value than another thread had stored by then: an entry of {@link World#staleLoads}.
 *
 * @param name the value, such as {@code shop.Till@179784.balance}
 * @param load the load
 * @param loaded what it returned, as a debugger writes it
 * @param store the last store before it, which this load did not see
 * @param stored what that stored
 * @param times how often a load at this place missed a store at that place
 */
public record StaleLoad(String name, Race.Access load, String loaded, Race.Access store, String stored, long times) {
    /** One line, with both accesses. */
    @Override
    public String toString() {
        return name + ": " + load.threadName() + " loaded " + loaded + " at " + load.location() + ", step " + load.step() + ", but "
                + store.threadName() + " had stored " + stored + " at " + store.location() + ", step " + store.step()
                + (times > 1 ? " (" + times + " times)" : "");
    }
}
