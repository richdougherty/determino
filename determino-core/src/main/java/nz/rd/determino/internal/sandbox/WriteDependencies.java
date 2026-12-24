package nz.rd.determino.internal.sandbox;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BinaryOperator;

/**
 * Write dependencies, at run time: what one thread's writes are ordered after, for any memory model: the loads each depends on, by data or by
 * control. The model says what "ordered after" is made of (a timestamp on ARM, a set of promises under the JMM)
 * by supplying a join, as with {@link AddressDependencies}. Which loads a store's value came from is found
 * once, in the bytecode, by {@link StoreSources}.
 *
 * <p>A load at a {@linkplain Sites#isContained contained} site matters only to the stores that list it among
 * their {@linkplain Sites#sources sources}; any other load matters to every later write of its thread. A write
 * with no site, or whose sources weren't traced, is ordered after every load the thread has made. Each is the
 * strong side: more is ordered than the hardware orders, never less.
 */
final class WriteDependencies<L> {
    private final Sites sites;
    private final BinaryOperator<L> join;
    /** What every later write is ordered after. */
    private L cap;
    /** Every load so far. */
    private L all;

    private final Map<Integer, L> at = new HashMap<>();

    WriteDependencies(Sites sites, L bottom, BinaryOperator<L> join) {
        this.sites = sites;
        this.join = join;
        this.cap = bottom;
        this.all = bottom;
    }

    /** The load at {@code site} (-1: none) was ordered at {@code view}. */
    void loaded(int site, L view) {
        all = join.apply(all, view);
        if (site >= 0 && sites.isContained(site)) {
            at.merge(site, view, join);
        } else {
            cap = join.apply(cap, view);
        }
    }

    /** Something every later write is ordered after (a load that might have faulted; a write's own place). */
    void raise(L view) {
        all = join.apply(all, view);
        cap = join.apply(cap, view);
    }

    /** A fence that keeps every load so far before the later writes. */
    void fence() {
        cap = all; // Every load joined both, or only all.
    }

    /** Every load so far: what a release is ordered after. */
    L all() {
        return all;
    }

    /** What the store at {@code site} is ordered after. */
    L before(int site) {
        int[] sources = site < 0 ? null : sites.sources(site);
        if (sources == null) {
            return all;
        }
        L v = cap;
        for (int s : sources) {
            L loaded = at.get(s);
            if (loaded != null) {
                v = join.apply(v, loaded);
            }
        }
        return v;
    }
}
