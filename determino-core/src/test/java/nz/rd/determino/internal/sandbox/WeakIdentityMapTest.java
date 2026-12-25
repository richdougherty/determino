package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class WeakIdentityMapTest {
    /** As an {@code IdentityHashMap} for keys that are held, whatever becomes of others. */
    @Test
    void agreesWithAnIdentityHashMap() {
        Random random = new Random(1);
        Object[] keys = new Object[200];
        for (int i = 0; i < keys.length; i++) {
            keys[i] = new String("the same");
        }
        WeakIdentityMap<Integer> map = new WeakIdentityMap<>();
        Map<Object, Integer> as = new IdentityHashMap<>();
        for (int i = 0; i < 50_000; i++) {
            Object k = keys[random.nextInt(keys.length)];
            int n = i;
            switch (random.nextInt(random.nextInt(500) == 0 ? 7 : 6)) {
                case 0 -> assertEquals(as.put(k, n), map.put(k, n));
                case 1 -> assertEquals(as.remove(k), map.remove(k));
                case 2 -> assertEquals(as.computeIfAbsent(k, x -> n), map.computeIfAbsent(k, () -> n));
                case 3 -> assertEquals(as.merge(k, n, Integer::sum), map.merge(k, n, Integer::sum));
                case 4 -> map.put(new Object(), n);
                case 5 -> assertEquals(as.get(k), map.get(k));
                default -> {
                    as.clear();
                    map.clear();
                }
            }
        }
        Map<Object, Integer> found = new IdentityHashMap<>();
        map.forEach(found::put);
        found.keySet().removeIf(k -> k.getClass() == Object.class);
        assertEquals(as.keySet(), found.keySet());
        as.forEach((k, n) -> assertEquals(n, found.get(k)));
    }

    @Test
    void dropsWhatNobodyHolds() {
        WeakIdentityMap<byte[]> map = new WeakIdentityMap<>();
        Object held = new Object();
        map.put(held, new byte[1]);
        for (int i = 0; i < 1000; i++) {
            map.put(new Object(), new byte[1000]);
        }
        System.gc();
        map.sweep();
        assertTrue(map.size() < 10, map.size() + " left");
        assertEquals(1, map.get(held).length);
    }

    /** Null was taken for a dead key: its entry went at the next sweep, whenever that was. */
    @Test
    void refusesANullKey() {
        WeakIdentityMap<Integer> map = new WeakIdentityMap<>();
        assertThrows(NullPointerException.class, () -> map.put(null, 1));
        assertNull(map.get(null));
        assertEquals(Set.of(), Set.copyOf(map.keys()));
    }
}
