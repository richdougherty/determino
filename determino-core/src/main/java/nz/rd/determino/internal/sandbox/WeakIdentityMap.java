package nz.rd.determino.internal.sandbox;

import java.lang.ref.WeakReference;
import java.util.function.Supplier;

/**
 * A minimal identity-keyed map that does not keep its keys alive, but does its values. Not thread-safe. A lookup allocates
 * nothing. When the host's collector takes a key makes no difference to a run: only who has the key can ask for its entry.
 * No key is null.
 */
public final class WeakIdentityMap<V> {
    private static final class Entry<V> extends WeakReference<Object> {
        final int hash;
        V value;
        Entry<V> next;

        Entry(Object key, int hash, V value, Entry<V> next) {
            super(key);
            this.hash = hash;
            this.value = value;
            this.next = next;
        }
    }

    private Entry<V>[] table = table(16);
    /** Entries, those of dead keys not yet swept included. */
    private int size;

    @SuppressWarnings("unchecked")
    private static <V> Entry<V>[] table(int length) {
        return new Entry[length];
    }

    private static int hash(Object key) {
        int h = System.identityHashCode(key); // The real one: this is host code.
        return h ^ h >>> 15;
    }

    private Entry<V> find(Object key, int hash) {
        for (Entry<V> e = table[hash & table.length - 1]; e != null; e = e.next) {
            if (e.hash == hash && e.refersTo(key)) {
                return e;
            }
        }
        return null;
    }

    private void add(Object key, int hash, V value) {
        if (key == null) {
            throw new NullPointerException("a key"); // It would be taken for a dead one, and swept.
        }
        if (size >= table.length) {
            Entry<V>[] old = table;
            table = table(old.length * 2);
            for (Entry<V> e : old) {
                while (e != null) {
                    Entry<V> next = e.next;
                    int i = e.hash & table.length - 1;
                    e.next = table[i];
                    table[i] = e;
                    e = next;
                }
            }
        }
        int i = hash & table.length - 1;
        table[i] = new Entry<>(key, hash, value, table[i]);
        size++;
    }

    public V get(Object key) {
        expunge();
        Entry<V> e = find(key, hash(key));
        return e == null ? null : e.value;
    }

    public V computeIfAbsent(Object key, Supplier<V> value) {
        expunge();
        int hash = hash(key);
        Entry<V> e = find(key, hash);
        if (e != null && e.value != null) {
            return e.value;
        }
        V made = value.get();
        put(key, made); // Looked for again: value may have used the map.
        return made;
    }

    public V put(Object key, V value) {
        expunge();
        int hash = hash(key);
        Entry<V> e = find(key, hash);
        if (e == null) {
            add(key, hash, value);
            return null;
        }
        V old = e.value;
        e.value = value;
        return old;
    }

    public V remove(Object key) {
        expunge();
        int hash = hash(key), i = hash & table.length - 1;
        for (Entry<V> e = table[i], before = null; e != null; before = e, e = e.next) {
            if (e.hash == hash && e.refersTo(key)) {
                if (before == null) {
                    table[i] = e.next;
                } else {
                    before.next = e.next;
                }
                size--;
                return e.value;
            }
        }
        return null;
    }

    public V merge(Object key, V value, java.util.function.BinaryOperator<V> join) {
        V old = get(key), now = old == null ? value : join.apply(old, value);
        put(key, now);
        return now;
    }

    public void clear() {
        table = table(16);
        size = 0;
        sinceSweep = 0;
    }

    /** The entries of the keys that are alive, in no order. */
    void forEach(java.util.function.BiConsumer<Object, V> to) {
        for (Entry<V> first : table) {
            for (Entry<V> e = first; e != null; e = e.next) {
                Object key = e.get();
                if (key != null) {
                    to.accept(key, e.value);
                }
            }
        }
    }

    /** The keys that are alive. */
    java.util.List<Object> keys() {
        java.util.List<Object> keys = new java.util.ArrayList<>();
        forEach((key, value) -> keys.add(key));
        return keys;
    }

    boolean containsKey(Object key) {
        expunge();
        return find(key, hash(key)) != null;
    }

    /** How many entries it has, some perhaps of keys that are gone. */
    int size() {
        return size;
    }

    /** Operations since the last sweep: a sweep is due once they reach the map's size. */
    private int sinceSweep;

    /**
     * Drops the entries of keys the host GC has collected, now and then. Lookups never need it (a
     * cleared key equals nothing), so it is only about memory, and a sweep per operation made every
     * map operation O(n). Sweeping once the operations since the last one reach the map's size
     * keeps it amortised O(1), and the map at most about twice its live size. Asks the keys
     * themselves, not a {@code ReferenceQueue}: the host enqueues cleared references on its own
     * Reference Handler thread, which can lag behind the GC.
     */
    private void expunge() {
        if (++sinceSweep >= Math.max(16, size)) {
            sweep();
        }
    }

    /** Drops the entries of keys the host GC has collected, now (a collection wants their values gone). */
    public void sweep() {
        sinceSweep = 0;
        for (int i = 0; i < table.length; i++) {
            Entry<V> before = null;
            for (Entry<V> e = table[i]; e != null; e = e.next) {
                if (e.refersTo(null)) {
                    if (before == null) {
                        table[i] = e.next;
                    } else {
                        before.next = e.next;
                    }
                    size--;
                } else {
                    before = e;
                }
            }
        }
    }
}
