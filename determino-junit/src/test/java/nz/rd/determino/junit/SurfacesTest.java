package nz.rd.determino.junit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * {@code @DeterminoTest} and {@code @DeterminoSettings} take the same settings, with the same types: a setting added to
 * one is added to the other ({@code aggressiveSpins} was once on one only). The test's own are which runs to make.
 */
class SurfacesTest {
    /** Which runs to make: the test's alone, not a setting a class or package gives. */
    private static final Set<String> SEARCH = Set.of("seeds", "seed", "pct", "explore", "maxRuns", "maxTime", "threads", "replay");

    private static Map<String, Class<?>> attributes(Class<?> annotation) {
        Map<String, Class<?>> out = new TreeMap<>();
        for (Method m : annotation.getDeclaredMethods()) {
            out.put(m.getName(), m.getReturnType());
        }
        return out;
    }

    @Test
    void annotationsAgree() {
        Map<String, Class<?>> test = attributes(DeterminoTest.class);
        test.keySet().removeAll(SEARCH);
        assertEquals(attributes(DeterminoSettings.class), test);
    }
}
