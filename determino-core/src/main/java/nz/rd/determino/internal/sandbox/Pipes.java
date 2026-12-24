package nz.rd.determino.internal.sandbox;

import java.io.IOException;
import java.net.SocketException;
import java.nio.channels.ClosedChannelException;
import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;

/**
 * The run's pipes ({@code java.nio.channels.Pipe}), as Linux's: what is written can be read at once, a read takes all
 * there is, up to what it asks for, and a pipe holds 64 KiB. (Linux's holds 16 pages, some of which are only partly full
 * after writes that aren't of whole pages, so it may hold a little less.) No connection's troubles: no resets, no short
 * reads.
 */
final class Pipes {
    private static final int CAPACITY = 65536;
    /** A write of no more goes in whole or not at all, and a pipe is ready to be written to when it has this much room. */
    private static final int ATOMIC = 4096;

    private final Machine machine;
    private final List<Pipe> pipes = new ArrayList<>();
    /** As a connection's: what a thread did before it wrote happens before what another does after its read. */
    private final Object sync = "the pipes";

    Pipes(Machine machine) {
        this.machine = machine;
    }

    private static final class Pipe {
        final String name;
        final byte[] bytes = new byte[CAPACITY];
        int first;
        int size;
        boolean sourceClosed;
        boolean sinkClosed;

        Pipe(String name) {
            this.name = name;
        }

        /** Whether it has room for some of a write of {@code n} bytes. */
        boolean takes(int n) {
            int room = CAPACITY - size;
            return n <= ATOMIC ? room >= n : room > 0;
        }

        int put(byte[] b, int off, int len) {
            int n = Math.min(len, CAPACITY - size);
            for (int i = 0; i < n; i++) {
                bytes[(first + size + i) % CAPACITY] = b[off + i];
            }
            size += n;
            return n;
        }

        int take(byte[] b, int len) {
            int n = Math.min(len, size);
            for (int i = 0; i < n; i++) {
                b[i] = bytes[(first + i) % CAPACITY];
            }
            first = (first + n) % CAPACITY;
            size -= n;
            return n;
        }
    }

    int open(Ctx ctx) {
        machine.step(ctx, Op.change("open a pipe", "pipes"));
        pipes.add(new Pipe("pipe " + pipes.size()));
        return pipes.size() - 1;
    }

    /** How many bytes it read, up to {@code b.length}; -1 at the end; 0 if there are none and it isn't to wait. */
    int read(Ctx ctx, int id, byte[] b, boolean waits) throws IOException {
        Pipe p = pipes.get(id);
        Op op = Op.change("read", p.name);
        if (waits) {
            ctx.await(
                    op,
                    () -> p.size > 0 || p.sinkClosed || p.sourceClosed || machine.world.net.interrupts(ctx),
                    Engine.NEVER);
            machine.world.net.throwIfInterrupted(ctx);
        } else {
            machine.step(ctx, op);
        }
        checkOpen(p.sourceClosed, waits);
        machine.networkSync(ctx, sync);
        return p.size > 0 ? p.take(b, b.length) : p.sinkClosed ? -1 : 0;
    }

    /** How many bytes of {@code b} it wrote: all, if it is to wait for the room. */
    int write(Ctx ctx, int id, byte[] b, boolean waits) throws IOException {
        Pipe p = pipes.get(id);
        Op op = Op.change("write to", p.name);
        int done = 0;
        do {
            int left = b.length - done;
            if (waits) {
                ctx.await(
                        op,
                        () -> p.takes(left) || p.sinkClosed || p.sourceClosed || machine.world.net.interrupts(ctx),
                        Engine.NEVER);
                machine.world.net.throwIfInterrupted(ctx);
            } else {
                machine.step(ctx, op);
            }
            checkOpen(p.sinkClosed, waits);
            if (p.sourceClosed) {
                throw new IOException("Broken pipe");
            }
            machine.networkSync(ctx, sync);
            done += p.takes(left) ? p.put(b, done, left) : 0;
        } while (waits && done < b.length);
        return done;
    }

    /** Closed by another thread: while it waited, which {@link SocketsRt#interruptibly} tells from the exception. */
    private static void checkOpen(boolean closed, boolean waits) throws IOException {
        if (closed) {
            throw waits ? new SocketException("Pipe closed") : new ClosedChannelException();
        }
    }

    void close(Ctx ctx, String self, int id, boolean source) {
        Pipe p = pipes.get(id);
        machine.step(
                ctx,
                Op.change(source ? "close the source of" : "close the sink of", p.name)
                        .changing(self));
        machine.networkSync(ctx, sync);
        if (source) {
            p.sourceClosed = true;
        } else {
            p.sinkClosed = true;
        }
    }

    /** Before an option of an end's is looked at or set. */
    void option(Ctx ctx, String self, int id, boolean sets) {
        String name = pipes.get(id).name;
        machine.step(ctx, sets ? Op.change("set up", name).changing(self) : Op.use("look at", name));
    }

    /** Not steps: what a selector's guard asks. */
    boolean readable(int id) {
        Pipe p = pipes.get(id);
        return p.size > 0 || p.sinkClosed || p.sourceClosed;
    }

    boolean writable(int id) {
        Pipe p = pipes.get(id);
        return p.takes(ATOMIC) || p.sourceClosed || p.sinkClosed;
    }
}
