package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.CallbackArrays;
import java.util.Set;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The JDK's code reads arrays from memory, as a class not stepped inside does. What a method of the program's wrote to one is there when it returns to that
 * code, and doesn't still wait in the thread's store buffer (X86_64): it read nulls and zeros.
 */
class CallbackArraysTest {
    private static Set<String> outcomes(String program, int bound) {
        return Scenario.of(CallbackArrays.class, program)
                .memoryModel(MemoryModel.X86_64)
                .explore(bound, Reduction.NEEDED_DEPARTURES)
                .outcomes()
                .keySet();
    }

    @ParameterizedTest
    @CsvSource({"returned, '[a, b] [a, b]'", "mapped, [c]", "filled, de", "throughAField, '[1, 2, 3]'", "byAConstructor, '3 [1, 2, 3]'"})
    @Tag("reproducer")
    void theJdksCodeReadsWhatTheProgramsMethodWrote(String program, String expected) {
        assertEquals(Set.of(expected), outcomes(program, 2));
    }

    @ParameterizedTest
    @EnumSource(
            value = Treatment.class,
            names = {"UNDER_TEST", "THREAD_SAFE", "NOT_THREAD_SAFE"})
    @Tag("reproducer")
    void soDoesAClassOfTheProgramsNotSteppedInside(Treatment treatment) {
        assertEquals(
                Set.of("3"),
                Scenario.of(CallbackArrays.class, "added")
                        .memoryModel(MemoryModel.X86_64)
                        .treat(treatment, CallbackArrays.Adder.class.getName())
                        .explore(2, Reduction.NEEDED_DEPARTURES)
                        .outcomes()
                        .keySet());
    }

    @Test
    void aStoreMayWaitAfterAReturnToTheProgram() {
        Set<String> seen = outcomes("storeThenLoad", 2);
        assertTrue(seen.contains("0 0"), seen::toString);
    }
}
