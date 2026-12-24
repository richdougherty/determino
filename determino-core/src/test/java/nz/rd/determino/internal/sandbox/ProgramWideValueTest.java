package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import nz.rd.determino.Option;
import nz.rd.determino.internal.scope.Scoped;
import org.junit.jupiter.api.Test;

/**
 * One rule for every scoped setting: a program-wide value covers every class no scope names, the JDK classes brought
 * inside included, as it does for the anomalies decided per access (CodeScopes). Before, sequentiallyConsistent (now
 * memoryModel per scope), unmodelledArrays (now unsteppedArrays) and pendingLoads covered only the program's own classes.
 */
class ProgramWideValueTest {
    private static final String OWN = "examples/litmus/Litmus";
    private static final String INSIDE = Program.SURROGATE + "java/util/concurrent/ConcurrentLinkedQueue";
    private static final String QUIET = Program.SURROGATE + "java/util/HashMap";

    private static Program program(Option<?> facet, Scoped<Boolean> value) {
        Rewriting r = Rewriting.NONE.withSurrogates(List.of("java.util.concurrent.*")).withScoped(facet, value);
        return new Program(ProgramWideValueTest.class.getClassLoader(), r);
    }

    @Test
    void aProgramWideValueCoversTheJdkClassesBroughtInside() {
        for (Option<?> f : List.of(Option.MEMORY_MODEL, Option.UNSTEPPED_ARRAYS, Option.PENDING_LOADS)) {
            Program on = program(f, Scoped.<Boolean>none().root(true));
            assertTrue(at(on, f, OWN), f.toString());
            assertTrue(at(on, f, INSIDE), f.toString());
            assertTrue(at(on, f, INSIDE.replace('/', '.')), f + ", by binary name");
            assertFalse(at(on, f, QUIET), f + ": a class inside only for its hashes is left as it is");
            Program named = program(f, Scoped.<Boolean>none().root(true).with("java.util.concurrent.*", false));
            assertTrue(at(named, f, OWN), f.toString());
            assertFalse(at(named, f, INSIDE), f + ": a scope that names it wins");
            assertFalse(at(program(f, Scoped.none()), f, INSIDE), f + ": unset, off");
        }
    }

    /** memoryModel("**", SEQUENTIAL) covers what sequentiallyConsistent() did: every class stepped inside, and no other. */
    @Test
    void sequentialFieldsOfEveryClassAreThoseOfTheClassesSteppedInside() {
        Program all = program(Option.MEMORY_MODEL, Scoped.<Boolean>none().with("**", true));
        assertTrue(at(all, Option.MEMORY_MODEL, OWN));
        assertTrue(at(all, Option.MEMORY_MODEL, INSIDE));
        assertFalse(at(all, Option.MEMORY_MODEL, QUIET), "a class not stepped inside has no fields the model sees");
    }

    private static boolean at(Program p, Option<?> f, String className) {
        ClassView v = p.view(className.replace('.', '/'));
        if (f == Option.MEMORY_MODEL) {
            return v.sequentialFields();
        }
        return f == Option.UNSTEPPED_ARRAYS ? v.unsteppedArrays() : v.pendingLoads();
    }
}
