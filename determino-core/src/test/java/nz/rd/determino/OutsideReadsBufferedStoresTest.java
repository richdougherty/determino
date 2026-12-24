package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * The JDK's code outside the run reads memory directly, not through a thread's store buffer (X86_64), so what a method of
 * the program's stored in an array reaches memory before it returns the array to that code. {@code ListResourceBundle}
 * calls the program's {@code getContents}, and found the rows of the new array still null. Brought inside, its reads go
 * through the model.
 */
class OutsideReadsBufferedStoresTest {
    @Test
    void anArrayReturnedToTheJdksCodeHasWhatWasStoredInIt() {
        for (MemoryModel model : List.of(MemoryModel.X86_64, MemoryModel.JMM)) {
            Outcome outside =
                    Scenario.main(examples.reuse.Bundle.class).memoryModel(model).run(Oracle.usual());
            assertEquals(List.of("v made=1 asked=1"), outside.output(), outside.toString());
        }
        Outcome inside = Scenario.main(examples.reuse.Bundle.class)
                .treat(Treatment.UNDER_TEST, "java.util.ListResourceBundle")
                .memoryModel(MemoryModel.X86_64)
                .run(Oracle.usual());
        assertEquals(List.of("v made=1 asked=1"), inside.output(), inside.toString());
    }
}
