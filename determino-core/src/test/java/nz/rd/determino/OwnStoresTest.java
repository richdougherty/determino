package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.subset.OwnStores;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Code not stepped inside stores to memory at once. What it stores by a call that the run has its own of ({@code
 * System.arraycopy}, a {@code VarHandle}) must be there by the call's end: under X86_64 it waited in the thread's buffer,
 * and then landed on top of the code's own next store. One thread, so one right answer: the JVM's.
 */
@Tag("reproducer")
class OwnStoresTest {
    @ParameterizedTest
    @ValueSource(
            strings = {"grown", "movedAlong", "elementByVarHandle", "fieldByVarHandle", "fieldByUpdater", "byReflection"})
    void aLibrarysOwnStoresStayInOrder(String program) throws Exception {
        for (Treatment treatment :
                new Treatment[] {Treatment.UNDER_TEST, Treatment.THREAD_SAFE, Treatment.NOT_THREAD_SAFE}) {
            for (MemoryModel model : MemoryModel.values()) {
                assertEquals(
                        "FINISHED " + OwnStores.Program.run(program),
                        Scenario.of(OwnStores.Program.class, "run", program)
                                .treat(treatment, "examples.subset.OwnStores")
                                .treat(Treatment.UNDER_TEST, "examples.subset.OwnStores$Program")
                                .memoryModel(model)
                                .run(Oracle.usual())
                                .toString(),
                        program + ", " + treatment + ", under " + model);
            }
        }
    }
}
