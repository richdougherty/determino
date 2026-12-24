package nz.rd.determino.internal.sandbox;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.function.Supplier;

/** A minimal identity-keyed map that does not keep its keys alive. Not thread-safe. */
public final class WeakIdentityMap<V> {
    private static final class Key extends WeakReference<Object> {
        private final int hash;

        Key(Object referent) {
            super(referent);
            this.hash = System.identityHashCode(referent); // The real one: this is host code.
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            Object referent = get();
            return o instanceof Key k && referent != null && referent == k.get();
        }
    }

    private final HashMap<Key, V> map = new HashMap<>();

    public V get(Object key) {
        expunge();
        return map.get(new Key(key));
    }

    public V computeIfAbsent(Object key, Supplier<V> value) {
        expunge();
        Key lookup = new Key(key);
        V v = map.get(lookup);
        if (v == null) {
            v = value.get();
            map.put(new Key(key), v);
        }
        return v;
    }

    public V put(Object key, V value) {
        expunge();
        return map.put(new Key(key), value);
    }

    public V remove(Object key) {
        expunge();
        return map.remove(new Key(key));
    }

    boolean containsKey(Object key) {
        expunge();
        return map.containsKey(new Key(key));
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
        if (++sinceSweep >= Math.max(16, map.size())) {
            sweep();
        }
    }

    /** Drops the entries of keys the host GC has collected, now (a collection wants their values gone). */
    public void sweep() {
        sinceSweep = 0;
        map.keySet().removeIf(k -> k.get() == null);
    }
}
