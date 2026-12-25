package determino.replace.java.nio.channels;

import determino.replace.java.nio.channels.spi.SelectorProvider;
import java.io.IOException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.IllegalBlockingModeException;
import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.internal.sandbox.SocketsRt;

/**
 * The guest's {@code java.nio.channels.SelectableChannel} in the sandbox. Interruptible, as the JDK's are: a blocking
 * operation entered with the interrupt status set, or interrupted while it waits, closes the channel and throws
 * {@code ClosedByInterruptException} ({@code SocketsRt.interruptibly}).
 */
public abstract class SelectableChannel implements java.nio.channels.InterruptibleChannel, SocketsRt.Opened {
    protected boolean blocking = true;
    protected boolean open = true;
    protected final List<SelectionKey> keys = new ArrayList<>();

    protected SelectableChannel() {}

    // A subclass outside this package (spi.AbstractSelectableChannel's own) reaches these through them.

    public abstract int validOps();

    /** What would not wait now, of {@link #validOps()}: a guard's question, not a step. */
    protected abstract int readyOps();

    protected abstract void implClose() throws IOException;

    /** For a call that will do nothing if it is: a step where it is, as {@code SocketsRt.found} says. */
    protected final boolean $determino$closed() {
        return !open && SocketsRt.found();
    }

    /** Before the channel is looked at or ({@code sets}) set up: a step on what it has open, if anything. */
    protected abstract void $determino$option(boolean sets);

    /** Whether it is open: as the sandbox asks, not the program. */
    @Override
    public final boolean $determino$isOpen() {
        return open;
    }

    /** Whether it blocks, likewise. */
    public final boolean $determino$isBlocking() {
        return blocking;
    }

    public SelectorProvider provider() {
        return SelectorProvider.provider();
    }

    public SelectableChannel configureBlocking(boolean block) throws IOException {
        $determino$option(true);
        if ($determino$closed()) {
            throw new ClosedChannelException();
        }
        for (SelectionKey k : keys) {
            if (block && k.live()) {
                throw new IllegalBlockingModeException();
            }
        }
        blocking = block;
        return this;
    }

    public boolean isBlocking() {
        SocketsRt.asks(this);
        return blocking;
    }

    public Object blockingLock() {
        return this;
    }

    public boolean isRegistered() {
        SocketsRt.asks(this);
        return !keys.isEmpty();
    }

    /** {@link #isRegistered}, for the channel's own use: no step. */
    protected final boolean $determino$registered() {
        return !keys.isEmpty();
    }

    public SelectionKey keyFor(Selector sel) {
        SocketsRt.asks(this);
        return key(sel);
    }

    private SelectionKey key(Selector sel) {
        for (SelectionKey k : keys) {
            if (k.selector() == sel) {
                return k;
            }
        }
        return null;
    }

    public SelectionKey register(Selector sel, int ops) throws ClosedChannelException {
        return register(sel, ops, null);
    }

    public SelectionKey register(Selector sel, int ops, Object att) throws ClosedChannelException {
        if ($determino$closed()) {
            throw new ClosedChannelException();
        }
        if (blocking) {
            throw new IllegalBlockingModeException();
        }
        if ((ops & ~validOps()) != 0) {
            throw new IllegalArgumentException();
        }
        SelectionKey k = key(sel);
        if (k == null) {
            k = new SelectionKey(this, sel, ops);
            k.attached(att);
            sel.register(k);
            if (!open) { // By another thread, as this one came to register it.
                k.cancel();
                throw new ClosedChannelException();
            }
            keys.add(k);
        } else {
            k.attach(att);
            k.interestOps(ops); // Cancelled, and not yet gone from the selector: CancelledKeyException.
        }
        return k;
    }

    /** A cancelled key goes at its selector's next select, or with the selector: until then the channel is registered. */
    void deregister(SelectionKey k) {
        keys.remove(k);
    }

    @Override
    public boolean isOpen() {
        SocketsRt.asks(this);
        return open;
    }

    @Override
    public void close() throws IOException {
        if (open) {
            implClose(); // Its step, if it has one, before what other threads see of it.
            open = false;
            for (SelectionKey k : List.copyOf(keys)) {
                k.cancel();
            }
        }
    }
}
