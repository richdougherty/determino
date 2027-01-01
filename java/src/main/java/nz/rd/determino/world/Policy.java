package nz.rd.determino.world;

import java.util.ArrayList;
import java.util.List;

/**
 * What a run does wherever the script leaves a choice: which thread goes next and for how long, when stores reach memory, when
 * network data arrives, and so on. Each part can be set by itself:
 *
 * <pre>{@code
 * world.run().policy(new Policy().quantum(100).network("delayed")).go();
 * world.setPolicy(Policy.chaos(7).threads("round-robin"));  // for all runs of this world
 * }</pre>
 */
public final class Policy {
    private final List<String> words = new ArrayList<>();

    /** The default: threads take turns, and data arrives at once. */
    public Policy() {}

    /** Each part at random, as with {@link World.Run#chaos}; the methods then set single parts to something else. Only legal choices, no faults. */
    public static Policy chaos(long seed) {
        return new Policy().with("chaos", Long.toUnsignedString(seed));
    }

    /** From text such as {@code quantum=100 network=delayed}, which {@link #toString} gives. */
    public static Policy parse(String text) {
        Policy policy = new Policy();
        text.lines().flatMap(line -> List.of(line.split(" ")).stream()).filter(word -> !word.isEmpty()).forEach(policy.words::add);
        return policy;
    }

    /**
     * {@code "round-robin"}: the first thread that can run, then the next, and so on. {@code "random"}: a random order with a fixed
     * quantum. {@code "random-quantum"}: a random order with quanta of random length, which can starve a thread for long
     * stretches. {@code "random-priority"}: random priorities; the runnable thread with the highest one runs,
     * including immediately when another thread wakes it, and at random points, a quantum apart on average, the running thread drops
     * to the lowest priority.
     */
    public Policy threads(String order) {
        return with("threads", order);
    }

    /** The maximum number of steps a thread runs before the next one is chosen: 10,000 by default. Unused with {@code "random-quantum"}. */
    public Policy quantum(long steps) {
        return with("quantum", Long.toString(steps));
    }

    /** A thread runs until it blocks. One that busy-waits never does, so such a run ends only at a point or by its maximum of steps. */
    public Policy untilBlocked() {
        return with("quantum", "none");
    }

    /**
     * Threads with this name have this priority, all others 0. The runnable thread with the highest priority runs
     * first; {@link #threads} breaks ties. The name can be a pattern such as {@code pool-*}; the first match counts.
     */
    public Policy priority(String name, int priority) {
        StringBuilder word = new StringBuilder();
        for (char c : name.toCharArray()) {
            word.append(Character.isWhitespace(c) || c == '%' ? String.format("%%%x;", (int) c) : String.valueOf(c));
        }
        return with("priority", word + ":" + priority);
    }

    /** When pending stores and loads complete: {@code "per-round"}, after each thread has had a turn, or {@code "random"}. */
    public Policy memory(String when) {
        return with("memory", when);
    }

    /**
     * When sent data arrives: {@code "immediate"}, stream data at once and datagrams once nothing else can happen; {@code "delayed"},
     * all data once nothing else can happen; or {@code "random"}, delayed, in pieces, and datagrams out of order.
     */
    public Policy network(String when) {
        return with("network", when);
    }

    /** When the disk writes what isn't synced: {@code "on-idle"}, once nothing else can happen, or {@code "random"}. */
    public Policy disk(String when) {
        return with("disk", when);
    }

    /** {@code "full"}, or {@code "partial"}: some reads and writes transfer fewer bytes than asked for. */
    public Policy transfers(String how) {
        return with("transfers", how);
    }

    /** {@code "normal"}, or {@code "spurious"}: {@code park} and {@code Object.wait} sometimes return without a reason. */
    public Policy wakeups(String how) {
        return with("wakeups", how);
    }

    /** {@code "on-idle"}: time passes only once nothing else can happen; or {@code "random"}: pauses between turns, and late timers. */
    public Policy time(String how) {
        return with("time", how);
    }

    /** {@code "on-demand"}, or {@code "random"}: collections also run at random points, in a JVM that a script may ask for them. */
    public Policy gc(String how) {
        return with("gc", how);
    }

    /** Selects the random choices. The same seed on the same world gives the same run. */
    public Policy seed(long seed) {
        return with("seed", Long.toUnsignedString(seed));
    }

    private Policy with(String name, String value) {
        words.add(name + "=" + value);
        return this;
    }

    /** As text, in the order in which it was set. */
    @Override
    public String toString() {
        return String.join(" ", words);
    }
}
