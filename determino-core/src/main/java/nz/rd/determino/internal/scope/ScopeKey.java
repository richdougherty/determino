package nz.rd.determino.internal.scope;

import java.util.function.BinaryOperator;

/**
 * One setting a scope can carry ({@link ScopeTable}): its name, and which value wins where two scopes that name a
 * place equally closely give it different values.
 *
 * @param <T> its values
 */
public final class ScopeKey<T> {
    private final String name;
    private final BinaryOperator<T> tie;

    private ScopeKey(String name, BinaryOperator<T> tie) {
        this.name = name;
        this.tie = tie;
    }

    /** A setting where, of two equally close scopes, the one added later wins. */
    public static <T> ScopeKey<T> of(String name) {
        return new ScopeKey<>(name, (earlier, later) -> later);
    }

    /** A setting where, of two equally close scopes, {@code tie} says which value wins. */
    public static <T> ScopeKey<T> of(String name, BinaryOperator<T> tie) {
        return new ScopeKey<>(name, tie);
    }

    T tie(T earlier, T later) {
        return tie.apply(earlier, later);
    }

    @Override
    public String toString() {
        return name;
    }
}
