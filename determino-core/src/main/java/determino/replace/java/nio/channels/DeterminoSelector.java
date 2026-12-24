package determino.replace.java.nio.channels;

import determino.replace.java.nio.channels.spi.SelectorProvider;
import java.io.IOException;
import java.nio.channels.ClosedSelectorException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import nz.rd.determino.internal.sandbox.SocketsRt;

/**
 * The sandbox's selector: its keys, and a select that is a wait in the machine, guarded by whether any key's channel
 * is ready for what the key was interested in as the select began (or a wakeup). As the JDK's, a select doesn't see
 * the keys registered and the interest changed while it waits: a program that needs it to must wake it.
 */
final class DeterminoSelector extends determino.replace.java.nio.channels.spi.AbstractSelector {
    private final String name = SocketsRt.selectorName();
    private final Set<SelectionKey> keys = new LinkedHashSet<>();
    private final Set<SelectionKey> cancelled = new LinkedHashSet<>();
    private final Set<SelectionKey> selected = new LinkedHashSet<>();
    /** What the select in progress waits for: each key's interest as it began. */
    private Map<SelectionKey, Integer> watched = Map.of();

    /** The last thread to select. */
    private String user;

    private boolean woken;
    private boolean open = true;

    @Override
    public boolean isOpen() {
        SocketsRt.asks(this);
        return open;
    }

    @Override
    public SelectorProvider provider() {
        return SelectorProvider.provider();
    }

    @Override
    public Set<SelectionKey> keys() {
        SocketsRt.asks(this);
        check();
        return Collections.unmodifiableSet(keys);
    }

    @Override
    public Set<SelectionKey> selectedKeys() {
        check();
        return new Selected(selected);
    }

    /** The selected keys as the program sees them: it may take keys out, never put one in. */
    private static final class Selected extends java.util.AbstractSet<SelectionKey> {
        private final Set<SelectionKey> of;

        Selected(Set<SelectionKey> of) {
            this.of = of;
        }

        @Override
        public Iterator<SelectionKey> iterator() {
            return of.iterator();
        }

        @Override
        public int size() {
            return of.size();
        }

        @Override
        public boolean contains(Object k) {
            return of.contains(k);
        }

        @Override
        public boolean remove(Object k) {
            return of.remove(k);
        }

        @Override
        public void clear() {
            of.clear();
        }
    }

    private void check() {
        if (!open) {
            throw new ClosedSelectorException();
        }
    }

    @Override
    protected void register(SelectionKey k) {
        check();
        SocketsRt.touch("register with " + name);
        check();
        keys.add(k);
    }

    @Override
    protected void cancelled(SelectionKey k) {
        cancelled.add(k);
    }

    @Override
    void changing(String what) {
        if (!SocketsRt.thread().equals(user)) {
            SocketsRt.touch(what + " of " + name);
        } else {
            SocketsRt.told(this); // The one that selects: no step, but another thread may ask.
        }
    }

    /** The cancelled keys go: from here, and from their channels. */
    private void dropCancelled() {
        for (SelectionKey k : cancelled) {
            keys.remove(k);
            selected.remove(k);
            k.channel().deregister(k);
        }
        cancelled.clear();
    }

    private void begin() {
        dropCancelled();
        user = SocketsRt.thread();
        watched = new LinkedHashMap<>();
        for (SelectionKey k : keys) {
            watched.put(k, k.interest());
        }
    }

    private boolean anyReady() {
        if (woken || !open) {
            return true;
        }
        for (Map.Entry<SelectionKey, Integer> w : watched.entrySet()) {
            SelectionKey k = w.getKey();
            if (k.live() && (w.getValue() & k.channel().readyOps()) != 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param timeout 0 for ever, negative not at all
     * @param action what to do with each ready key, in place of selecting it; or null
     */
    private int doSelect(long timeout, Consumer<SelectionKey> action) {
        check();
        SocketsRt.select(this::begin, this::anyReady, timeout, name);
        woken = false;
        dropCancelled();
        int n = 0;
        for (Map.Entry<SelectionKey, Integer> w : List.copyOf(watched.entrySet())) {
            SelectionKey k = w.getKey();
            if (!k.live()) {
                continue;
            }
            int ready = w.getValue() & k.interest() & k.channel().readyOps();
            if (ready == 0) {
                continue;
            }
            if (action != null) {
                k.ready = ready;
                action.accept(k);
                check();
                n++;
            } else if (selected.add(k)) {
                k.ready = ready;
                n++;
            } else if ((k.ready | ready) != k.ready) {
                k.ready |= ready;
                n++;
            }
        }
        return n;
    }

    private static long timeout(long millis) {
        if (millis < 0) {
            throw new IllegalArgumentException("Negative timeout");
        }
        return millis;
    }

    @Override
    public int selectNow() throws IOException {
        return doSelect(-1, null);
    }

    @Override
    public int select(long timeout) throws IOException {
        return doSelect(timeout(timeout), null);
    }

    @Override
    public int select() throws IOException {
        return doSelect(0, null);
    }

    @Override
    public int selectNow(Consumer<SelectionKey> action) throws IOException {
        return doSelect(-1, java.util.Objects.requireNonNull(action));
    }

    @Override
    public int select(Consumer<SelectionKey> action, long timeout) throws IOException {
        return doSelect(timeout(timeout), java.util.Objects.requireNonNull(action));
    }

    @Override
    public int select(Consumer<SelectionKey> action) throws IOException {
        return doSelect(0, java.util.Objects.requireNonNull(action));
    }

    @Override
    public Selector wakeup() {
        SocketsRt.touch("wake " + name);
        woken = true;
        return this;
    }

    @Override
    public void close() throws IOException {
        if (open) {
            SocketsRt.touch("close " + name);
            open = false;
            for (SelectionKey k : new ArrayList<>(keys)) {
                k.cancel();
                k.channel().deregister(k);
            }
            keys.clear();
            cancelled.clear();
            selected.clear();
        }
    }
}
