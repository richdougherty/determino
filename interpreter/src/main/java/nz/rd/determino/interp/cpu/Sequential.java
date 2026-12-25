package nz.rd.determino.interp.cpu;

import java.util.function.UnaryOperator;

/** One memory, every access at once and in one order. What Java promises a program without data races. */
public final class Sequential implements Memory {
    @Override
    public Object load(int thread, Loc loc, long addressDep, LoadKind kind) {
        return loc.peek();
    }

    @Override
    public long lastDep() {
        return 0;
    }

    @Override
    public void store(int thread, Loc loc, Object value, long addressDep, long dataDep, StoreKind kind) {
        loc.poke(value);
    }

    @Override
    public Object atomic(int thread, Loc loc, long addressDep, long dataDep, UnaryOperator<Object> update, LoadKind load, StoreKind store) {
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
    public void concurrent() {}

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
