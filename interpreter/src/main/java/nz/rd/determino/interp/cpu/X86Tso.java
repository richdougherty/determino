package nz.rd.determino.interp.cpu;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * x86-64's order of stores, in steps (the spec's x86-64.md K2, F1; design.md 13.9): a store goes to its thread's own
 * buffer; the thread reads its own latest pending store back; a pending store reaching memory is a step of its own, in
 * the order stored; a locked instruction and a full barrier first empty the thread's buffer.
 */
public final class X86Tso implements Memory {
    private record Buffered(Loc loc, Object value) {}

    private final List<ArrayDeque<Buffered>> buffers = new ArrayList<>();
    private boolean concurrent;

    private ArrayDeque<Buffered> buffer(int thread) {
        while (buffers.size() <= thread) {
            buffers.add(new ArrayDeque<>());
        }
        return buffers.get(thread);
    }

    @Override
    public Object load(int thread, Loc loc, long addressDep, LoadKind kind) {
        if (concurrent) {
            for (Iterator<Buffered> it = buffer(thread).descendingIterator(); it.hasNext();) {
                Buffered p = it.next();
                if (p.loc.equals(loc)) {
                    return p.value;
                }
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
        if (concurrent) {
            buffer(thread).addLast(new Buffered(loc, value));
        } else {
            loc.poke(value);
        }
    }

    private void drain(int thread) {
        ArrayDeque<Buffered> b = buffer(thread);
        while (!b.isEmpty()) {
            Buffered p = b.removeFirst();
            p.loc.poke(p.value);
        }
    }

    @Override
    public Object atomic(int thread, Loc loc, long addressDep, long dataDep, UnaryOperator<Object> update, LoadKind load, StoreKind store) {
        drain(thread);
        Object old = loc.peek();
        Object v = update.apply(old);
        if (v != NO_WRITE) {
            loc.poke(v);
        }
        return old;
    }

    @Override
    public void barrier(int thread, Barrier b) {
        if (b == Barrier.LWSYNC || b == Barrier.ISYNC) {
            throw new IllegalArgumentException(b + " is not an x86 barrier");
        }
        if (b == Barrier.FULL) {
            drain(thread);
        }
    }

    @Override
    public long published(int thread) {
        drain(thread);
        return 0;
    }

    @Override
    public void concurrent() {
        concurrent = true;
    }

    @Override
    public List<Pending> pending() {
        List<Pending> out = new ArrayList<>();
        for (int t = 0; t < buffers.size(); t++) {
            if (!buffers.get(t).isEmpty()) {
                out.add(new Pending(t, buffers.get(t).peekFirst().loc));
            }
        }
        return out;
    }

    private Object lastFinished;

    @Override
    public Object lastFinished() {
        return lastFinished;
    }

    @Override
    public void runPending(int i) {
        for (ArrayDeque<Buffered> b : buffers) {
            if (!b.isEmpty() && i-- == 0) {
                Buffered p = b.removeFirst();
                lastFinished = p.value();
                p.loc.poke(p.value);
                return;
            }
        }
        throw new IllegalStateException();
    }

    @Override
    public List<Loc> buffered(int thread) {
        return buffer(thread).stream().map(Buffered::loc).toList();
    }

    @Override
    public boolean hasPending(int thread) {
        return thread < buffers.size() && !buffers.get(thread).isEmpty();
    }

    @Override
    public String name() {
        return "x86-TSO";
    }

    @Override
    public boolean hasState() {
        return true;
    }

    /** Each thread's stores that have not reached memory, in order. */
    @Override
    public void state(nz.rd.determino.interp.Digest d) {
        d.add(concurrent).add(buffers.size());
        for (ArrayDeque<Buffered> b : buffers) {
            d.add(b.size());
            for (Buffered p : b) {
                d.value(p.loc.base).add(p.loc.index).add(p.loc.half).value(p.value);
            }
        }
    }
}
