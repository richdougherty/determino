package nz.rd.determino.interp.cpu;

import java.util.List;
import java.util.function.UnaryOperator;

/**
 * One memory: a finished store is there for every thread at once. x86-64 and AArch64 (whose published stepwise model,
 * "Flat", has one memory too).
 */
public final class FlatStorage implements Storage {
    @Override
    public void write(int thread, Loc loc, Object value) {
        loc.poke(value);
    }

    @Override
    public void arrives(int thread, Loc loc) {}

    @Override
    public Object read(int thread, Loc loc) {
        return loc.peek();
    }

    @Override
    public Object atomic(int thread, Loc loc, UnaryOperator<Object> update) {
        Object old = loc.peek();
        Object w = update.apply(old);
        if (w != Memory.NO_WRITE) {
            loc.poke(w);
        }
        return old;
    }

    @Override
    public Object barrier(int thread, Memory.Barrier kind) {
        return kind;
    }

    @Override
    public boolean passed(Object barrier) {
        return true;
    }

    @Override
    public void pass(Object barrier) {}

    @Override
    public void observes(int thread, int of) {}

    @Override
    public void ended(int thread) {}

    @Override
    public boolean readsOrderWrites() {
        return false;
    }

    @Override
    public List<Loc> behind(int thread, Loc loc) {
        return List.of();
    }
}
