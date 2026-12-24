package nz.rd.determino.internal.sandbox;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The one way anything crosses between the host, the harness and a node: as plain data, copied. Scalars and
 * strings as they are; a {@code byte[]} cloned; lists and maps rebuilt, immutable, in the order they were given.
 * Anything else is refused: an object of one side's classes means nothing on the other, and a shared mutable one
 * would be memory nobody models.
 */
public final class Bridge {
    private Bridge() {}

    public static Object copy(Object o) {
        if (o == null
                || o instanceof String
                || o instanceof Boolean
                || o instanceof Character
                || (o instanceof Number && Program.definedName(o.getClass()).startsWith("java.lang."))) {
            return o;
        }
        if (o instanceof byte[] b) {
            return b.clone();
        }
        if (o instanceof List<?> l) {
            List<Object> out = new ArrayList<>(l.size());
            for (Object x : l) {
                out.add(copy(x));
            }
            return Collections.unmodifiableList(out);
        }
        if (o instanceof Map<?, ?> m) {
            Map<Object, Object> out = new LinkedHashMap<>();
            m.forEach((k, v) -> out.put(copy(k), copy(v)));
            return Collections.unmodifiableMap(out);
        }
        throw new IllegalArgumentException("only plain data crosses between nodes and the host, not a "
                + o.getClass().getName());
    }

    public static boolean isPlain(Object o) {
        return o == null
                || o instanceof String
                || o instanceof Boolean
                || o instanceof Character
                || (o instanceof Number && Program.definedName(o.getClass()).startsWith("java.lang."));
    }

    public static Object[] copyAll(Object[] args) {
        Object[] out = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            out[i] = copy(args[i]);
        }
        return out;
    }
}
