package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.memory.Escapes;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("reproducer")
class ClassFactsTest {
    @Test
    void whatLetsThisOutOfItsConstructor() {
        for (Class<?> c : List.of(Escapes.Keeps.class, Escapes.KeepsToo.class)) {
            assertFalse(letsThisOut(c), c.toString());
        }
        for (Class<?> c :
                List.of(Escapes.Stores.class, Escapes.StoresLater.class, Escapes.Calls.class, Escapes.Captures.class, Escapes.Arrays.class, Escapes.Links.class)) {
            assertTrue(letsThisOut(c), c.toString());
        }
    }

    private static boolean letsThisOut(Class<?> c) {
        Program p = new Program(ClassFactsTest.class.getClassLoader());
        return new ClassFacts(p, new SurrogateNames(p)).letsThisOut(c.getName().replace('.', '/'));
    }
}
