package nz.rd.determino.internal.jdk;

import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiFunction;

/**
 * {@code jdk.internal.loader.ClassLoaderValue}, as {@code java.util.logging}'s copy inside a run uses it (its custom
 * levels, by class loader): a copy outside {@code java.base} can't name the JDK's. One value per loader, made once.
 */
public final class ClassLoaderValue<V> {
    private final Map<ClassLoader, V> values = new WeakHashMap<>();

    public synchronized V computeIfAbsent(
            ClassLoader loader, BiFunction<? super ClassLoader, ? super ClassLoaderValue<V>, ? extends V> make) {
        V v = values.get(loader);
        if (v == null) {
            v = make.apply(loader, this);
            values.put(loader, v);
        }
        return v;
    }
}
