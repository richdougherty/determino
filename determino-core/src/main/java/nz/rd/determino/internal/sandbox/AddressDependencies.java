package nz.rd.determino.internal.sandbox;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BinaryOperator;

/**
 * Address dependencies, at run time, for any memory model: what a read through a reference must be ordered after,
 * given the loads that produced the reference. (A write's own dependencies are {@link WriteDependencies}.) The model says what "ordered after" is made of (a vector clock under the
 * JMM, a timestamp on ARM, a taint bit for speculation) by supplying a join; the bookkeeping is the same.
 *
 * <p>Each load records its view against the object it returned, per load site and over all of them. A later read
 * through that object asks with the sites that the rewriter found produce its receiver ({@link Sites.Site#sources}):
 * exactly those loads if every one is known, else every load that ever gave this thread the object (stronger, so
 * it hides outcomes and never invents one). One instance per thread.
 *
 * <p>A read of an array's element is ordered after the loads that its index was computed from too, where the rewriter
 * found them ({@link Sites#indexes}). An index that came in as a parameter or from a call isn't traced: such a read may
 * return an older value than hardware would (a gap: more is allowed than should be). And an index's loads are known by
 * where they are in the code, not by round: in a loop, an element is read after the loads of earlier rounds' indexes
 * too, so an old value that hardware may give there isn't found (a gap the other way). Keeping only the latest round
 * would give what no hardware does, where a frame still holds an earlier round's index.
 *
 * <p>Everything a use needs arrives with it (the object and its site's sources): nothing is kept from one hook
 * call for the next to find.
 */
final class AddressDependencies<L> {
    /** The site of a load that has none, as one through {@code Unsafe}: all of a thread's are one. */
    static final int UNSITED = -1;

    /** The site of the load of an array's element through {@code Unsafe} at an offset that a load gave: it is after every load that gave one. */
    static final int UNSITED_ELEMENT = -2;

    private static final class Carried<L> {
        L any;
        final Map<Integer, L> bySite = new HashMap<>();
    }

    private final BinaryOperator<L> join;
    private final L bottom;
    private final WeakIdentityMap<Carried<L>> carried = new WeakIdentityMap<>();

    private final Sites sites;
    /** What the loads that indexes are computed from ({@link Sites#makesIndex}) carried, by site. */
    private final Map<Integer, L> index = new HashMap<>();

    /** @param bottom the view that orders after nothing */
    AddressDependencies(Sites sites, L bottom, BinaryOperator<L> join) {
        this.sites = sites;
        this.bottom = bottom;
        this.join = join;
    }

    /** Every view it has is one that all threads have now ({@link Model#collected}). */
    void forget() {
        carried.clear();
        index.clear();
    }

    /** The load at {@code site} returned {@code value}, carrying {@code view} (null: nothing). */
    void loaded(Object value, int site, L view) {
        // One with no site always is: whether anything makes an index of it could depend on what earlier runs loaded.
        if (view != null && (site < 0 || sites.makesIndex(site))) {
            index.merge(site < 0 ? UNSITED : site, view, join);
        }
        if (!carries(value)) {
            return;
        }
        Carried<L> c = carried.computeIfAbsent(value, Carried::new);
        L v = view == null ? bottom : view;
        c.bySite.merge(site, v, join);
        if (view != null) {
            c.any = c.any == null ? view : join.apply(c.any, view);
        }
    }

    /**
     * What the read at {@code site} (-1: none) through {@code receiver} is ordered after: the loads that gave the
     * receiver, and for an array's element, those that gave the index. Null for nothing.
     */
    L dependency(Object receiver, int[] sources, int site) {
        L v = dependency(receiver, sources);
        if (site == UNSITED_ELEMENT) {
            for (L carried : index.values()) {
                v = v == null ? carried : join.apply(v, carried);
            }
            return v;
        }
        int[] from = sites.indexes(site);
        if (from != null) {
            for (int load : from) {
                L carried = index.get(load);
                if (carried != null) {
                    v = v == null ? carried : join.apply(v, carried);
                }
            }
        }
        return v;
    }

    /** What a read through {@code receiver} is ordered after, or null for nothing. */
    L dependency(Object receiver, int[] sources) {
        Carried<L> c = receiver == null ? null : carried.get(receiver);
        if (c == null) {
            return null;
        }
        if (sources != null) {
            L exact = bottom;
            boolean known = true;
            for (int s : sources) {
                L v = c.bySite.get(s);
                if (v == null) {
                    known = false;
                    break;
                }
                exact = join.apply(exact, v);
            }
            if (known) {
                return exact;
            }
        }
        return c.any;
    }

    /** The call last made into instrumented code, whose arguments' sources its callee's parameters may take; null for none. */
    private Sites.HandOver pending;

    /** A call is about to be made, its arguments produced by {@code call}'s sources. */
    void handOver(Sites.HandOver call) {
        pending = call;
    }

    /**
     * The method just entered has parameter {@code parameter} ({@code this} included) holding {@code value}. If the call
     * that handed over is this one (the same name, descriptor and static-ness: the callee ran next, not a lambda's
     * forwarding method or a callback from code the model doesn't see), the parameter's site carries exactly what the
     * argument's loads did, as any load site does; otherwise reads through it fall back to every load that gave the
     * thread the object, as for an untraced receiver.
     */
    void parameter(Object value, Sites.Parameter parameter) {
        Sites.HandOver call = pending;
        if (call != null && (!call.callee().equals(parameter.method()) || parameter.last())) {
            pending = null; // Taken, or not this method's.
        }
        if (!carries(value)) {
            return;
        }
        int[] sources = call == null
                        || !call.callee().equals(parameter.method())
                        || parameter.index() >= call.arguments().length
                ? null
                : call.arguments()[parameter.index()];
        Carried<L> c = carried.get(value);
        if (sources == null) {
            if (c != null && c.bySite.containsKey(parameter.site()) && c.any != null) {
                c.bySite.merge(parameter.site(), c.any, join); // An earlier call's view: no longer exact.
            }
            return;
        }
        L exact = bottom;
        for (int s : sources) {
            L v = c == null ? null : c.bySite.get(s);
            if (v == null) {
                if (c == null || c.any == null) {
                    break; // Nothing ever ordered a read through it: nor does this parameter.
                }
                exact = join.apply(exact, c.any);
                break;
            }
            exact = join.apply(exact, v);
        }
        carried.computeIfAbsent(value, Carried::new).bySite.merge(parameter.site(), exact, join);
    }

    /** A value as a choice's label shows it: an object by its class, never by the program's {@code toString}. */
    static String shown(Object value) {
        return value == null || !carries(value)
                ? String.valueOf(value)
                : value.getClass().getSimpleName();
    }

    /**
     * Whether reads through a value can be told apart at all: boxes and strings have no fields the model tracks. Other
     * {@code Number}s may: an {@code AtomicInteger}, a {@code LongAdder}, a class of the program's own.
     */
    static boolean carries(Object v) {
        return v != null
                && !(v instanceof Integer
                        || v instanceof Long
                        || v instanceof Double
                        || v instanceof Float
                        || v instanceof Short
                        || v instanceof Byte
                        || v.getClass() == java.math.BigInteger.class
                        || v.getClass() == java.math.BigDecimal.class
                        || v instanceof String
                        || v instanceof Boolean
                        || v instanceof Character
                        || v instanceof Class<?>);
    }
}
