package nz.rd.determino.world;

import java.util.List;

/**
 * A field or array element as it is in memory, and as each thread sees it: what {@link AbstractProcess#views} returns.
 *
 * @param name its name, such as {@code Box.ready}
 * @param address that of its first byte
 * @param isVolatile whether the field is volatile
 * @param inMemory its value in memory, using the types of {@link EmulatedObject#get}
 * @param threads what each thread sees
 */
public record Views(String name, long address, boolean isVolatile, Object inMemory, List<View> threads) {
    /** Stands in {@link View#pendingStores} for a value that depends on a load that is not done. */
    public static final Object UNKNOWN = new Object() {
        @Override
        public String toString() {
            return "unknown";
        }
    };

    /**
     * How one thread sees the location now.
     *
     * @param thread the thread
     * @param mayLoad the values that its next load may return, the newest first. None: it has to wait for its own stores
     * @param pendingStores its own stores to the location that no other thread can see yet, the oldest first; {@link #UNKNOWN} for one
     *     whose value depends on a load that is not done
     */
    public record View(EmulatedThread thread, List<Object> mayLoad, List<Object> pendingStores) {
        @Override
        public String toString() {
            return thread.name().orElse(thread.id()) + ": may load " + mayLoad
                    + (pendingStores.isEmpty() ? "" : ", pending stores " + pendingStores);
        }
    }

    /** What this thread sees. */
    public View of(EmulatedThread thread) {
        return threads.stream().filter(v -> v.thread().equals(thread)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(thread + " is no live thread of this process"));
    }

    @Override
    public String toString() {
        return name + ": " + inMemory + " in memory; " + String.join("; ", threads.stream().map(View::toString).toList());
    }
}
