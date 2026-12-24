package nz.rd.determino.internal.scope;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Settings per scope: entries that each give one {@link ScopeKey} a value for a {@link Scope}, in layers. A lookup asks
 * for one facet at one place (a class, a method, a loop) and gets the value of the closest scope that names the place
 * and gives that facet ({@link Scope#compareTo}), in the top layer that has one; null if none does. A layer above
 * wins whatever its scope: a run's own settings sit over the JDK's defaults ({@code JdkScopes.DEFAULTS}) and replace
 * them where they say anything.
 *
 * <p>Immutable, and safe to share between threads. Lookups of a class as a whole are cached.
 */
public final class ScopeTable {
    private record Entry(Scope scope, Object value) {}

    public static final ScopeTable EMPTY = new ScopeTable(List.of());

    /** Per facet, its entries in each layer, top layer first. */
    private final List<Map<ScopeKey<?>, List<Entry>>> layers;

    private final Map<ScopeKey<?>, Map<String, Object>> cache = new ConcurrentHashMap<>();
    private static final Object NONE = new Object();

    private ScopeTable(List<Map<ScopeKey<?>, List<Entry>>> layers) {
        this.layers = layers;
    }

    /** A table of one layer. */
    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final Map<ScopeKey<?>, List<Entry>> entries = new HashMap<>();
        private boolean any;

        /** {@code facet} is {@code value} in {@code scope}. */
        public <T> Builder put(Scope scope, ScopeKey<T> facet, T value) {
            entries.computeIfAbsent(facet, k -> new ArrayList<>())
                    .add(new Entry(scope, java.util.Objects.requireNonNull(value)));
            any = true;
            return this;
        }

        /** {@code facet} is {@code value} in each of {@code scopes}, parsed ({@link Scope#parse}). */
        public <T> Builder put(java.util.Collection<String> scopes, ScopeKey<T> facet, T value) {
            for (String s : scopes) {
                put(Scope.parse(s), facet, value);
            }
            return this;
        }

        public ScopeTable build() {
            Map<ScopeKey<?>, List<Entry>> m = new HashMap<>();
            entries.forEach((f, e) -> m.put(f, List.copyOf(e)));
            return any ? new ScopeTable(List.of(Map.copyOf(m))) : EMPTY;
        }
    }

    /** This table's layers over {@code below}'s: where this one says anything of a facet, it wins. */
    public ScopeTable over(ScopeTable below) {
        if (below.layers.isEmpty()) {
            return this;
        }
        if (layers.isEmpty()) {
            return below;
        }
        List<Map<ScopeKey<?>, List<Entry>>> all = new ArrayList<>(layers);
        all.addAll(below.layers);
        return new ScopeTable(List.copyOf(all));
    }

    public boolean isEmpty() {
        return layers.isEmpty();
    }

    /** {@code facet} for the class {@code className} (binary or internal name) as a whole, or null if no scope gives it. */
    @SuppressWarnings("unchecked")
    public <T> T get(ScopeKey<T> facet, String className) {
        Map<String, Object> byClass = cache.computeIfAbsent(facet, k -> new ConcurrentHashMap<>());
        Object v = byClass.get(className);
        if (v == null) {
            v = lookup(facet, className.replace('/', '.'), null, -1, -1);
            byClass.put(className, v == null ? NONE : v);
        }
        return v == NONE ? null : (T) v;
    }

    /** Whether {@code facet} is true for the class {@code className} as a whole ({@link #get}). */
    public boolean is(ScopeKey<Boolean> facet, String className) {
        return Boolean.TRUE.equals(get(facet, className));
    }

    /**
     * {@code facet} at the {@code nth} loop (from 1; -1 not known), at {@code line}, of {@code className}'s
     * {@code method} (or the method as a whole: line and nth -1), or null if no scope gives it.
     */
    @SuppressWarnings("unchecked")
    public <T> T get(ScopeKey<T> facet, String className, String method, int line, int nth) {
        return (T) lookup(facet, className.replace('/', '.'), method, line, nth);
    }

    private Object lookup(ScopeKey<?> facet, String className, String method, int line, int nth) {
        @SuppressWarnings("unchecked")
        ScopeKey<Object> f = (ScopeKey<Object>) facet;
        for (Map<ScopeKey<?>, List<Entry>> layer : layers) {
            List<Entry> entries = layer.get(facet);
            if (entries == null) {
                continue;
            }
            Scope best = null;
            Object value = null;
            for (Entry e : entries) {
                if (!e.scope().matches(className, method, line, nth)) {
                    continue;
                }
                int c = best == null ? 1 : e.scope().compareTo(best);
                if (c > 0) {
                    best = e.scope();
                    value = e.value();
                } else if (c == 0) {
                    value = f.tie(value, e.value());
                }
            }
            if (best != null) {
                return value;
            }
        }
        return null;
    }

    /** The scopes that give {@code facet}, in the top layer first, as given: for people. */
    public List<String> scopes(ScopeKey<?> facet) {
        List<String> out = new ArrayList<>();
        for (Map<ScopeKey<?>, List<Entry>> layer : layers) {
            for (Entry e : layer.getOrDefault(facet, List.of())) {
                out.add(e.scope() + "=" + e.value());
            }
        }
        return out;
    }
}
