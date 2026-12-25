package nz.rd.determino.interp.cpu;

import java.util.function.UnaryOperator;

/** One memory, every access at once and in one order. What Java promises a program without data races. */
public final class Sequential implements Memory {
    /** Says which of the accesses Java doesn't order; null as long as nobody asks, or there is one thread. */
    private HappensBefore order;
    private HappensBefore.Asker asker;

    public void ask(HappensBefore.Asker asker) {
        this.asker = asker;
    }

    @Override
    public Object load(int thread, Loc loc, long addressDep, LoadKind kind) {
        if (order != null) {
            if (kind == LoadKind.PLAIN) {
                order.plain(thread, loc, false);
            } else {
                order.orders(thread, loc);
            }
        }
        return loc.peek();
    }

    @Override
    public long lastDep() {
        return 0;
    }

    @Override
    public void store(int thread, Loc loc, Object value, long addressDep, long dataDep, StoreKind kind) {
        if (order != null) {
            if (kind == StoreKind.PLAIN) {
                order.plain(thread, loc, true);
            } else {
                order.orders(thread, loc);
            }
        }
        loc.poke(value);
    }

    @Override
    public long published(int thread) {
        return order == null ? 0 : order.published(thread);
    }

    @Override
    public void observes(int thread, long stamp) {
        if (order != null) {
            order.observes(thread, stamp);
        }
    }

    @Override
    public Object atomic(int thread, Loc loc, long addressDep, long dataDep, UnaryOperator<Object> update, LoadKind load, StoreKind store) {
        if (order != null) {
            order.orders(thread, loc);
        }
        Object old = loc.peek();
        Object v = update.apply(old);
        if (v != NO_WRITE) {
            loc.poke(v);
        }
        return old;
    }

    @Override
    public void barrier(int thread, Barrier b) {}

    @Override
    public void concurrent() {
        order = asker == null ? null : new HappensBefore(asker);
    }

    @Override
    public String name() {
        return "sequential";
    }

    @Override
    public boolean hasState() {
        return true;
    }

    @Override
    public void state(nz.rd.determino.interp.Digest d) {}
}
