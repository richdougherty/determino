package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.BeforeSuper;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Other objects' fields read and written in a constructor before {@code super(..)}, as in {@code super(box.x)}: accesses
 * like any other. They were the JVM's own, unseen: no switch between them, and under a model where stores wait, a
 * thread didn't see its own. Found by H2, whose {@code TableBase} reads a field so that was written just before.
 */
@Tag("reproducer")
class BeforeSuperTest {
    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void aThreadReadsItsOwnWrites(MemoryModel model) {
        Scenario s = Scenario.of(BeforeSuper.class, "own").memoryModel(model);
        assertEquals("1 2", s.run(Oracle.usual()).label());
        assertEquals("1 2", s.run(new Script()).label(), "its stores waiting for as long as they may");
        assertEquals(Set.of("1 2"), outcomes(s));
    }

    /** The constructor was refused, "can't follow a constructor of": a hook before {@code super(..)} pushed one value more. */
    @Test
    void aCapturedVariableIsStoredBeforeAThreadGroupsConstructor() {
        for (MemoryModel m : MemoryModel.values()) {
            Scenario s = Scenario.of(BeforeSuper.class, "group").memoryModel(m);
            assertEquals("group captured", s.run(Oracle.usual()).label(), m.name());
        }
    }

    @Test
    void anotherThreadCanWriteBetweenTheReads() {
        assertEquals(
                Set.of("0 0", "0 1", "1 0", "1 1"),
                outcomes(Scenario.of(BeforeSuper.class, "reads").memoryModel(MemoryModel.SEQUENTIAL)));
    }

    @Test
    void anotherThreadCanReadBetweenTheWrites() {
        Scenario s = Scenario.of(BeforeSuper.class, "writes");
        assertEquals(Set.of("0 0", "0 1", "2 1"), outcomes(s.memoryModel(MemoryModel.SEQUENTIAL)));
        assertTrue(outcomes(s.memoryModel(MemoryModel.JMM)).contains("2 0"), "in either order for the JMM");
    }

    private static Set<String> outcomes(Scenario s) {
        return s.explore(2, Reduction.NEEDED_DEPARTURES, 5_000).outcomes().keySet();
    }
}
