package nz.rd.determino.internal.host;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * The escape detector names the engine's thread class by its binary name ({@link Escapes#ENGINE_THREAD}): a rename in
 * the engine leaves it naming nothing, and the detector then never sees a thread's code begin.
 */
class EscapesThreadBodyTest {
    @Test
    void theEngineThreadClassItNamesHasTheMainItBrackets() throws Exception {
        Class<?> thread = Class.forName(Escapes.ENGINE_THREAD.replace('/', '.'));
        assertEquals(void.class, thread.getDeclaredMethod("main").getReturnType());
    }
}
