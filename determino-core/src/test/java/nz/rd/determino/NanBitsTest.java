package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.jdk.NanBits;
import java.util.List;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** A compare-and-set of a float or a double compares bits, as the JVM's does: two NaNs can differ. */
@Tag("reproducer")
class NanBitsTest {
    @Test
    void twoNansOfDifferentBitsAreTwoValues() throws Exception {
        for (String program : List.of("fields", "elements", "filled")) {
            Object onJvm = NanBits.class.getMethod(program).invoke(null);
            for (MemoryModel model : MemoryModel.values()) {
                assertEquals(
                        "FINISHED " + onJvm,
                        Scenario.of(NanBits.class, program).memoryModel(model).run(Oracle.usual()).toString(),
                        program + " under " + model);
            }
        }
    }
}
