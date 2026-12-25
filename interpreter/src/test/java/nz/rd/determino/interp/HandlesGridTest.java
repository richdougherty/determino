package nz.rd.determino.interp;

import org.junit.jupiter.api.Test;

/** VarHandles and MethodHandles called with each type for each, cell by cell (probe.grid.Handles), against the JVM this test runs on. */
class HandlesGridTest {
    @Test
    void conversions() throws Throwable {
        IoGridTest.same((String) probe.grid.Handles.run("all"), "Handles", "all");
    }
}
