package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.NamesCopies;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The JDK looks a type up by the name it shows before it links a method handle, a reflective call or a proxy, and finds
 * its own class where the run has a copy. Each line that {@link NamesCopies} gives is the JVM's: a line is {@code
 * operation=result}, or {@code operation!error}.
 */
@Tag("reproducer")
class NamesCopiesTest {
    private static String run(String method, MemoryModel model) {
        return Scenario.of(NamesCopies.class, method)
                .memoryModel(model)
                .treat(Treatment.UNDER_TEST, "java.util.concurrent.**")
                .run(Oracle.usual())
                .label();
    }

    @ParameterizedTest
    @ValueSource(strings = {"here", "childFirst", "parentFirst", "noParent"})
    void asOnTheJvm(String method) throws Exception {
        String jvm = (String) NamesCopies.class.getMethod(method).invoke(null);
        assertEquals("", jvm.lines().filter(l -> l.matches("\\w+!.*")).reduce("", String::concat));
        assertEquals(jvm, run(method, MemoryModel.SEQUENTIAL));
        assertEquals(jvm, run(method, MemoryModel.JMM));
    }

    /** With java.util.concurrent outside, as it is by default: its classes are the JDK's own there. */
    @Test
    void withTheDefaultTreatment() throws Exception {
        assertEquals(
                NamesCopies.childFirst(),
                Scenario.of(NamesCopies.class, "childFirst")
                        .memoryModel(MemoryModel.SEQUENTIAL)
                        .run(Oracle.usual())
                        .label());
    }
}
