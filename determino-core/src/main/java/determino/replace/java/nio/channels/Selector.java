package determino.replace.java.nio.channels;

import determino.replace.java.nio.channels.spi.SelectorProvider;
import java.io.IOException;
import java.util.Set;
import java.util.function.Consumer;

/** The guest's {@code java.nio.channels.Selector} in the sandbox: abstract, as the JDK's (network libraries wrap one). */
public abstract class Selector implements java.io.Closeable {
    protected Selector() {}

    public static Selector open() throws IOException {
        return new DeterminoSelector();
    }

    public abstract boolean isOpen();

    public abstract SelectorProvider provider();

    public abstract Set<SelectionKey> keys();

    public abstract Set<SelectionKey> selectedKeys();

    public abstract int selectNow() throws IOException;

    public abstract int select(long timeout) throws IOException;

    public abstract int select() throws IOException;

    public abstract Selector wakeup();

    @Override
    public abstract void close() throws IOException;

    public int select(Consumer<SelectionKey> action, long timeout) throws IOException {
        int n = select(timeout);
        drain(action);
        return n;
    }

    public int select(Consumer<SelectionKey> action) throws IOException {
        int n = select();
        drain(action);
        return n;
    }

    public int selectNow(Consumer<SelectionKey> action) throws IOException {
        int n = selectNow();
        drain(action);
        return n;
    }

    private void drain(Consumer<SelectionKey> action) {
        for (SelectionKey k : new java.util.ArrayList<>(selectedKeys())) {
            selectedKeys().remove(k);
            action.accept(k);
        }
    }

    /** A channel registered with this selector (on the selector the channel names: a wrapper passes it on). */
    protected void register(SelectionKey k) {
        throw new UnsupportedOperationException("register with a selector the sandbox didn't make");
    }

    protected void cancelled(SelectionKey k) {}

    /**
     * What a thread that may not be the one selecting is about to do to a key: in a step, so that a search tries it
     * before that select and after. A selecting thread's own doings need none.
     */
    void changing(String what) {}
}
