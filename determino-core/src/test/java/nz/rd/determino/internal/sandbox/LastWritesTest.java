package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The run's record of last writes is emptied at each step that may write anything, so to empty it must cost little. */
class LastWritesTest {
    /** A HashMap that is cleared keeps its table, and each later clear walks all of it: 10% of a library's runs. */
    @Test
    @Tag("reproducer")
    void aMapThatGrewLargeIsNotEmptiedInPlace() {
        Map<String, Integer> map = new HashMap<>();
        map.put("a", 1);
        assertSame(map, Memory.emptied(map));
        assertEquals(Map.of(), map);
        for (int i = 0; i < 10_000; i++) {
            map.put("a" + i, i);
        }
        Map<String, Integer> next = Memory.emptied(map);
        assertNotSame(map, next);
        assertEquals(Map.of(), next);
    }
}
