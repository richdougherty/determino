package nz.rd.determino.internal.scope;

import java.util.ArrayList;
import java.util.List;

/**
 * One setting a sandbox gives per scope ({@code Sandbox.with(option, scope, on)} and the like): a value for
 * every class no scope names (the program-wide value, the root: {@code x(boolean)}), and values for scopes ({@code x(scope, value)}),
 * in the order given. Every scoped setting composes the same way: the closest scope that names a class wins
 * ({@link Scope#compareTo}); of two that name it equally closely, the one given later; where no scope names it, the
 * root, for every class inside, the JDK's brought inside included (the caller says which classes it covers:
 * {@link #at}). Giving a scope
 * again replaces its value, and moves it last. Immutable.
 *
 * @param <T> its values
 */
public final class Scoped<T> {
    /** A scope and its value, as given. */
    public record Entry<T>(String scope, T value) {}

    private static final Scoped<?> NONE = new Scoped<>(null, List.of());

    private final T root;
    private final List<Entry<T>> entries;

    private Scoped(T root, List<Entry<T>> entries) {
        this.root = root;
        this.entries = List.copyOf(entries);
    }

    /** Nothing given: no root, no scopes. */
    @SuppressWarnings("unchecked")
    public static <T> Scoped<T> none() {
        return (Scoped<T>) NONE;
    }

    /** The program-wide value, for every class no scope names, or null if never given. */
    public T root() {
        return root;
    }

    /** The scopes given, in order. */
    public List<Entry<T>> entries() {
        return entries;
    }

    /** Whether nothing is given. */
    public boolean isEmpty() {
        return root == null && entries.isEmpty();
    }

    /** The same, with the root {@code value}; the scopes stay. */
    public Scoped<T> root(T value) {
        return new Scoped<>(java.util.Objects.requireNonNull(value), entries);
    }

    /** The same, with {@code scope} (checked, {@link Scope#parse}) given {@code value}: last, replacing it if given before. */
    public Scoped<T> with(String scope, T value) {
        String s = scope.trim();
        Scope.parse(s);
        List<Entry<T>> all = new ArrayList<>();
        for (Entry<T> e : entries) {
            if (!e.scope().equals(s)) {
                all.add(e);
            }
        }
        all.add(new Entry<>(s, java.util.Objects.requireNonNull(value)));
        return new Scoped<>(root, all);
    }

    /** The key a {@link #table} keeps its values under. */
    @SuppressWarnings("unchecked")
    public static <T> ScopeKey<T> key() {
        return (ScopeKey<T>) KEY;
    }

    private static final ScopeKey<Object> KEY = ScopeKey.of("value");

    /** The scopes as a table, under {@link #key} (the root isn't in it: {@link #at}). */
    public ScopeTable table() {
        ScopeTable.Builder b = ScopeTable.builder();
        for (Entry<T> e : entries) {
            b.put(Scope.parse(e.scope()), Scoped.<T>key(), e.value());
        }
        return b.build();
    }

    /**
     * The value at the class {@code className} (binary or internal name; a JDK copy by the JDK class's own name) in
     * {@code table} ({@link #table}, built once), else the root if the root covers the class ({@code covered}), else
     * {@code otherwise}.
     */
    public T at(ScopeTable table, String className, boolean covered, T otherwise) {
        if (!table.isEmpty()) {
            T v = table.get(Scoped.<T>key(), className);
            if (v != null) {
                return v;
            }
        }
        return covered && root != null ? root : otherwise;
    }

    /**
     * As {@code Sandbox.describe()} gives it, or null if as by default: the root as {@code name} (off, the default, is
     * left out; a value other than a boolean as {@code name(v)}), then the scopes as {@code name(scope,scope=false)}.
     */
    public String described(String name) {
        return described(name, false);
    }

    /**
     * {@link #described(String)}, where the root is on by default ({@code rootOnByDefault}: the sandbox's anomalies
     * have it on): then a root given on is left out, and one given off is {@code name(false)}.
     */
    public String described(String name, boolean rootOnByDefault) {
        List<String> d = new ArrayList<>();
        if (root != null && !Boolean.valueOf(rootOnByDefault).equals(root)) {
            d.add(Boolean.TRUE.equals(root) ? name : name + "=" + root);
        }
        for (var e : entries) {
            d.add(name + "(" + e.scope() + ")" + (Boolean.TRUE.equals(e.value()) ? "" : "=" + e.value()));
        }
        return d.isEmpty() ? null : String.join(" ", d);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Scoped<?> s && java.util.Objects.equals(s.root, root) && s.entries.equals(entries);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(root, entries);
    }

    @Override
    public String toString() {
        String d = described("scoped");
        return d == null ? "none" : d;
    }
}
