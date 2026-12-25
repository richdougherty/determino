package nz.rd.determino.internal.sandbox;

import java.util.HashMap;
import java.util.Map;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Op;

/**
 * The run's names for objects, and their identity hashes: the same object has the same name, and the same
 * hash, in every run that reaches it the same way.
 */
final class Names {
    private final Machine machine;
    /** Weakly: a name mustn't be what keeps an object from the collector. */
    final WeakIdentityMap<String> byObject = new WeakIdentityMap<>();
    /** How many objects of a class each thread has named so far, by {@code SimpleName@thread}. */
    private final Map<String, Integer> named = new HashMap<>();

    private static final Op HASHED = Op.use("identity hash", Op.ANYTHING);

    /** What each object's hash is made from, by the first thread to ask for it. Weakly, as above. */
    private final WeakIdentityMap<String> hashed = new WeakIdentityMap<>();
    /** How many objects with no name each thread has had the hash of, by class and thread. */
    private final Map<String, Integer> hashes = new HashMap<>();

    Names(Machine machine) {
        this.machine = machine;
    }

    /** An object's name: its class, the thread that first used it here, and how many that thread had named of the class. */
    String name(Ctx ctx, Object o) {
        if (o instanceof Class<?> c) {
            return simpleName(c) + ".class";
        }
        return byObject.computeIfAbsent(o, () -> {
            String cls = simpleName(o.getClass());
            String key = cls + "@" + ctx.id();
            return key + "#" + named.merge(key, 1, Integer::sum);
        });
    }

    /** The class's simple name; a hidden class's without the address the JVM adds ({@code Racer/0x00007f99c857d000}). */
    private static String simpleName(Class<?> c) {
        String name = c.getSimpleName();
        int address = name.indexOf('/');
        if (address < 0) {
            return name;
        }
        int dimensions = name.indexOf('[');
        return name.substring(0, address) + (dimensions < 0 ? "" : name.substring(dimensions));
    }

    /** The name an object has been given, or null if no step has touched it yet: never names it. */
    String nameIfAny(Object o) {
        return byObject.get(o);
    }

    /**
     * A hash made from the object's name, or, of one that has none yet, from the thread that asks, the class, and how many
     * such of that class the thread had asked for: 31 bits and never 0, like HotSpot's. It gives no name, as that would go
     * by how many objects the thread had named: a thread names a lock, say, on its way to the step that takes it, if no
     * other came to it first, so which of two began first showed in the hash of its next new object, and no step said so.
     * An object that threads share may still have another hash in another run though no steps conflict: a search is told
     * that it goes by anything.
     */
    int identityHash(Ctx ctx, Object o) {
        ctx.engine().unseen(HASHED);
        String from = hashed.computeIfAbsent(o, () -> {
            String name = byObject.get(o);
            if (name != null) {
                return name;
            }
            String key = simpleName(o.getClass()) + "@" + ctx.id() + " hashed";
            return key + "#" + hashes.merge(key, 1, Integer::sum);
        });
        long x = (from.hashCode() ^ machine.config.options().hashSalt() * 0x9E3779B97F4A7C15L)
                * 0xBF58476D1CE4E5B9L;
        int h = (int) (x ^ x >>> 31);
        h ^= h >>> 16;
        h &= 0x7fffffff;
        int bits = machine.config.jvm().identityHashBits();
        if (bits > 0 && bits < 31) {
            return 1 + (h & ((1 << bits) - 1)); // Sandbox.identityHashBits: few values, so collisions.
        }
        return h == 0 ? 1 : h;
    }
}
