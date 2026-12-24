package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.litmus.Litmus;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Every surface takes the one rule grammar, {@code name[(scope)][=value]} and {@code treat(scope)=PRESET}, and
 * describe() prints it: what describe() says, given back by name, makes the same scenario; and the Java API has each
 * row's method.
 */
class SurfacesTest {
    private static Scenario base(MemoryModel m, Edition e) {
        return Scenario.of(Litmus.class, "MP").edition(e).memoryModel(m);
    }

    /** Each token of {@code s.describe()} after the model and edition, given by name to a fresh scenario. */
    private static void roundTrips(Scenario s, MemoryModel m, Edition e) {
        String[] tokens = s.describe().split(" ");
        Scenario again = base(m, e);
        for (String t : Arrays.copyOfRange(tokens, 2, tokens.length)) {
            again = Option.with(again, t);
        }
        assertEquals(s.describe(), again.describe());
    }

    @Test
    void whatDescribeSaysIsWhatTheRulesAreByName() {
        MemoryModel m = MemoryModel.X86_64;
        Edition e = Edition.E2026_12_MINIMAL;
        roundTrips(base(m, e).loadBuffering(false).processors(4).hashSalt(7), m, e);
        roundTrips(base(m, e).compilerReorderings().with(Option.COMPILER_REORDERINGS, "examples.scoped.lib.**", false), m, e);
        roundTrips(base(m, e).treat(Treatment.THREAD_SAFE, "examples.subset.**")
                .treat(Treatment.UNDER_TEST, "examples.subset.cache.**")
                .treat(Treatment.UNDER_TEST, "java.util.HashMap"), m, e);
        roundTrips(base(m, e).with(Option.STEPS, "examples.subset.Service", Treatment.Steps.AT_CALLS), m, e);
        roundTrips(base(m, e).memoryModel("examples.lib.*", MemoryModel.SEQUENTIAL).unsteppedArrays("examples.lib.Checksum"), m, e);
        roundTrips(base(m, e).with(Option.CONCURRENT_USE, "**", Treatment.ConcurrentUse.EXPLORED).stepLimit(5000), m, e);
        roundTrips(base(m, e).preciseGc().interrupts("worker-*"), m, e);
        roundTrips(Option.with(base(m, e), "faults=0.5,OUT_OF_MEMORY"), m, e);
    }

    @Test
    void theGrammarsRefusals() {
        Scenario s = base(MemoryModel.X86_64, Edition.E2026_12_TYPICAL);
        assertEquals("processors takes no scope: processors=VALUE, not processors(com.acme.**)=4",
                assertThrows(IllegalArgumentException.class, () -> Option.with(s, "processors(com.acme.**)=4")).getMessage());
        assertEquals("memoryModel(scope) takes a value: memoryModel(scope)=VALUE",
                assertThrows(IllegalArgumentException.class, () -> Option.with(s, "memoryModel(com.acme.**)")).getMessage());
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Option.with(s, "treat(com.acme.**)"))
                .getMessage().startsWith("treat(com.acme.**): treat takes a preset"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Option.with(s, "hoistedReads(com.acme.**"))
                .getMessage().startsWith("a rule is name, name=value, name(scope) or name(scope)=value"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Option.with(s, "hoistedReads=com.acme.**"))
                .getMessage().contains("hoistedReads(scope)"), "the old form says the new one");
        // treat for the run, and the CLI's and annotations' sugar.
        assertEquals(Option.with(s, "treat(com.acme.**)=THREAD_SAFE").describe(), Option.treat(s, "com.acme.**=THREAD_SAFE").describe());
        assertEquals(s.describe() + " treat=THREAD_SAFE", Option.with(s, "treat=THREAD_SAFE").describe());
        assertEquals(s.describe() + " hoistedReads(com.acme.**)=false", Option.without(s, "hoistedReads(com.acme.**)").describe());
    }

    /**
     * Each option has its method on the Java API, named as the row, but those that only a value of another type or a
     * generic call sets: the treatment options ({@code treat}, {@code with(Option, scope, value)}). A cluster's own
     * option is {@link Cluster}'s.
     */
    @Test
    void everyRowHasItsMethods() {
        Set<String> methods = new TreeSet<>();
        for (Class<?> c : List.of(Sandbox.class, Cluster.class)) {
            for (Method m : c.getMethods()) {
                if (Modifier.isPublic(m.getModifiers())) {
                    methods.add(m.getName());
                }
            }
        }
        List<String> missing = new ArrayList<>();
        for (Option<?> o : Option.values()) {
            if (!o.treatment() && !methods.contains(o.text())) {
                missing.add(o.text());
            }
        }
        assertEquals(List.of(), missing);
        for (String generic : List.of("with", "without", "treat", "memoryModel", "edition")) {
            assertTrue(methods.contains(generic), generic);
        }
    }
}
