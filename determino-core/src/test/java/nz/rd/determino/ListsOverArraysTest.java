package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.memory.ListsOverArrays;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import nz.rd.determino.internal.engine.SystemProperties;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A list over an array, given to the JDK's code, is read at a step: a search tries another thread's store just before it and
 * just after ("0 1" was never found), and no later read of the array is older ("1 0" was).
 */
class ListsOverArraysTest {
    private static Set<String> outcomes(MemoryModel model, String way) {
        return Scenario.of(ListsOverArrays.class, "given", way)
                .memoryModel(model)
                .explore(2)
                .outcomes()
                .keySet();
    }

    @ParameterizedTest
    @EnumSource(
            value = MemoryModel.class,
            names = {"SEQUENTIAL", "X86_64", "JMM"})
    void theJdksReadsAreSeen(MemoryModel model) {
        List<String> wrong = new ArrayList<>();
        for (String way : ListsOverArrays.ways()) {
            Set<String> found = outcomes(model, way);
            if (!Set.of("0 0", "0 1", "1 1").equals(found)) {
                wrong.add(way + ": " + found);
            }
        }
        assertEquals(List.of(), wrong);
    }

    /**
     * Not covered: a list inside another object that the JDK's code goes through (an Optional, a {@code List.of}, a key looked
     * up in a {@code Map.of}). Finding it would take a look inside everything that is printed or hashed. Accepted: a store just
     * between the two reads is missed by a search that leaves out runs. One that makes them all finds it, and one that checks
     * what it leaves out (the build's profile {@code checked}) says so.
     */
    @Test
    void aListInsideAnotherObjectIsNotLookedFor() {
        Scenario s = Scenario.of(ListsOverArrays.class, "given", ListsOverArrays.INSIDE).memoryModel(MemoryModel.SEQUENTIAL);
        assertEquals(Set.of("0 0", "0 1", "1 1"), s.explore(2, Reduction.NONE).outcomes().keySet());
        if ("checked".equals(System.getProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT))) {
            AssertionError said = assertThrows(AssertionError.class, () -> s.explore(2));
            assertTrue(said.getMessage().contains("ends as no other does: 0 1"), said.getMessage());
        } else {
            assertEquals(Set.of("0 0", "1 1"), s.explore(2).outcomes().keySet());
        }
    }
}
