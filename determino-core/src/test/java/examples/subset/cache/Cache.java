package examples.subset.cache;

import java.util.function.Function;

/**
 * A one-entry cache with a check-then-act race: two threads that miss together both load. Explored (UNDER_TEST), a
 * run finds the second load; treated as THREAD_SAFE, each call is atomic and it never happens.
 */
public final class Cache {
    private String key;
    private String value;
    private int loads;

    public String get(String k, Function<String, String> loader) {
        if (k.equals(key)) {
            return value;
        }
        String v = loader.apply(k);
        loads++;
        key = k;
        value = v;
        return v;
    }

    public int loads() {
        return loads;
    }
}
