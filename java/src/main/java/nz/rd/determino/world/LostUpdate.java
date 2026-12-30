package nz.rd.determino.world;

/**
 * An update that can be lost: an entry of {@link World#lostUpdates}.
 *
 * @param name the value, such as {@code shop.Till.balance}
 * @param load the thread's load of the value
 * @param store its later store to it
 * @param other a store of another thread that can happen between the two, wherever it was in this run
 */
public record LostUpdate(String name, Race.Access load, Race.Access store, Race.Access other) {
    @Override
    public String toString() {
        return name + ": " + load + "; " + store + "; in between: " + other;
    }
}
