package nz.rd.determino.internal.guest;

import java.util.Collection;
import java.util.Dictionary;
import java.util.Enumeration;
import java.util.Hashtable;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;
import nz.rd.determino.internal.sandbox.HostTable;

/**
 * A {@link Properties} where the program has a {@link Hashtable} or a {@link Dictionary}. The run has {@code Hashtable} as
 * its own copy, and {@code Properties} as the JDK's, which the JDK's code takes and gives: not a subclass of that copy.
 * Loaded inside, like the program's own classes; every method is the {@code Properties}' own.
 */
public final class PropertiesTable extends Hashtable<Object, Object> implements HostTable {
    private static final long serialVersionUID = 1;

    private final transient Properties p;

    public PropertiesTable(Properties p) {
        super(1);
        this.p = p;
    }

    @Override
    public Properties determino$host() {
        return p;
    }

    @Override
    public int size() {
        return p.size();
    }

    @Override
    public boolean isEmpty() {
        return p.isEmpty();
    }

    @Override
    public Enumeration<Object> keys() {
        return p.keys();
    }

    @Override
    public Enumeration<Object> elements() {
        return p.elements();
    }

    @Override
    public boolean contains(Object value) {
        return p.contains(value);
    }

    @Override
    public boolean containsValue(Object value) {
        return p.containsValue(value);
    }

    @Override
    public boolean containsKey(Object key) {
        return p.containsKey(key);
    }

    @Override
    public Object get(Object key) {
        return p.get(key);
    }

    @Override
    public Object put(Object key, Object value) {
        return p.put(key, value);
    }

    @Override
    public Object remove(Object key) {
        return p.remove(key);
    }

    @Override
    public void putAll(Map<?, ?> t) {
        p.putAll(t);
    }

    @Override
    public void clear() {
        p.clear();
    }

    @Override
    public Object clone() {
        return p.clone();
    }

    @Override
    public String toString() {
        return p.toString();
    }

    @Override
    public Set<Object> keySet() {
        return p.keySet();
    }

    @Override
    public Set<Map.Entry<Object, Object>> entrySet() {
        return p.entrySet();
    }

    @Override
    public Collection<Object> values() {
        return p.values();
    }

    @Override
    public boolean equals(Object o) {
        return o == this || o instanceof Map<?, ?> m && p.entrySet().equals(m.entrySet());
    }

    @Override
    public int hashCode() {
        return p.hashCode();
    }

    @Override
    public Object getOrDefault(Object key, Object other) {
        return p.getOrDefault(key, other);
    }

    @Override
    public void forEach(BiConsumer<? super Object, ? super Object> action) {
        p.forEach(action);
    }

    @Override
    public void replaceAll(BiFunction<? super Object, ? super Object, ?> f) {
        p.replaceAll(f);
    }

    @Override
    public Object putIfAbsent(Object key, Object value) {
        return p.putIfAbsent(key, value);
    }

    @Override
    public boolean remove(Object key, Object value) {
        return p.remove(key, value);
    }

    @Override
    public boolean replace(Object key, Object before, Object after) {
        return p.replace(key, before, after);
    }

    @Override
    public Object replace(Object key, Object value) {
        return p.replace(key, value);
    }

    @Override
    public Object computeIfAbsent(Object key, Function<? super Object, ?> f) {
        return p.computeIfAbsent(key, f);
    }

    @Override
    public Object computeIfPresent(Object key, BiFunction<? super Object, ? super Object, ?> f) {
        return p.computeIfPresent(key, f);
    }

    @Override
    public Object compute(Object key, BiFunction<? super Object, ? super Object, ?> f) {
        return p.compute(key, f);
    }

    @Override
    public Object merge(Object key, Object value, BiFunction<? super Object, ? super Object, ?> f) {
        return p.merge(key, value, f);
    }
}
