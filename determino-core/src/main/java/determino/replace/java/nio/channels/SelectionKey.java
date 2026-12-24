package determino.replace.java.nio.channels;

import nz.rd.determino.internal.sandbox.SocketsRt;

/** The guest's {@code java.nio.channels.SelectionKey} in the sandbox. */
public class SelectionKey {
    public static final int OP_READ = 1;
    public static final int OP_WRITE = 4;
    public static final int OP_CONNECT = 8;
    public static final int OP_ACCEPT = 16;

    private final SelectableChannel channel;
    private final Selector selector;
    private volatile int interest;
    volatile int ready;
    private volatile boolean valid = true;
    /** Volatile, as the JDK's; swapped with no step between the read and the write, so atomically. */
    private volatile Object attachment;

    SelectionKey(SelectableChannel channel, Selector selector, int interest) {
        this.channel = channel;
        this.selector = selector;
        this.interest = interest;
    }

    public SelectableChannel channel() {
        return channel;
    }

    public Selector selector() {
        return selector;
    }

    public boolean isValid() {
        SocketsRt.asks(selector);
        return valid;
    }

    /** Whether it is valid, as the sandbox asks: no step. */
    boolean live() {
        return valid;
    }

    public void cancel() {
        if (valid) {
            selector.changing("cancel a key");
            valid = false;
            selector.cancelled(this);
        }
    }

    public int interestOps() {
        SocketsRt.asks(selector);
        check();
        return interest;
    }

    /** What a select goes by: no step of its own. */
    int interest() {
        check();
        return interest;
    }

    public SelectionKey interestOps(int ops) {
        change(ops, 0);
        return this;
    }

    public int interestOpsOr(int ops) {
        return change(ops, ~0);
    }

    public int interestOpsAnd(int ops) {
        check();
        selector.changing("change a key's interest");
        int old = interest();
        interest = old & ops;
        return old;
    }

    /** Sets {@code ops}, keeping those of {@code keep} that it had; what it had. The step first, then all of it at once. */
    private int change(int ops, int keep) {
        check();
        if ((ops & ~channel.validOps()) != 0) {
            throw new IllegalArgumentException("invalid ops " + ops);
        }
        selector.changing("change a key's interest"); // A select in progress doesn't see it; the next does.
        int old = interest();
        interest = old & keep | ops;
        return old;
    }

    public int readyOps() {
        check();
        return ready;
    }

    private void check() {
        if (!valid && SocketsRt.found()) {
            throw new java.nio.channels.CancelledKeyException();
        }
    }

    public final boolean isReadable() {
        return (readyOps() & OP_READ) != 0;
    }

    public final boolean isWritable() {
        return (readyOps() & OP_WRITE) != 0;
    }

    public final boolean isConnectable() {
        return (readyOps() & OP_CONNECT) != 0;
    }

    public final boolean isAcceptable() {
        return (readyOps() & OP_ACCEPT) != 0;
    }

    public final Object attach(Object ob) {
        selector.changing("attach to a key"); // Or a select between a register and this couldn't find it without.
        return attached(ob);
    }

    /** With no step: for a key that nobody else has. */
    Object attached(Object ob) {
        Object old = attachment;
        attachment = ob;
        return old;
    }

    public final Object attachment() {
        selector.changing("look at what is attached to a key");
        return attachment;
    }
}
