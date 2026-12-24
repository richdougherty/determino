package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Test;

/**
 * A static field read by {@code Field.get} from a class loaded but never initialised: the read initialises it, as the
 * JVM's does. Found running LZ4's {@code LZ4Factory} (its {@code classInstance}), whose instances were all null.
 */
class StaticByReflectionTest {
    @Test
    void fieldGetInitialisesTheClass() {
        assertEquals("made", Scenario.of(examples.reflect.StaticByReflection.class, "run").run(Oracle.usual()).label());
        assertEquals("made", Scenario.of(examples.reflect.StaticByReflection.class, "forName").run(Oracle.usual()).label());
    }
}
