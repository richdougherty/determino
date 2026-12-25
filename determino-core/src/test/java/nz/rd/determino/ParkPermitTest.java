package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.interrupts.ParkPermit;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * An interrupt leaves a park permit, as on HotSpot. Without it a program that goes on in the JVM was reported as a deadlock,
 * and a park that isn't in a loop returned early only with spurious wakeups on.
 */
class ParkPermitTest {
    @ParameterizedTest
    @Tag("reproducer")
    @CsvSource({
        "afterClearing,false true",
        "afterAParkItEnded,true",
        "afterASleepItEnded,false",
        "beforeItStarted,true",
        "onAVirtualThread,false true"
    })
    void anInterruptLeavesAPermit(String program, String expected) throws Exception {
        assertEquals(expected, ParkPermit.class.getMethod(program).invoke(null), "this JVM");
        for (MemoryModel model : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.JMM}) {
            assertEquals(
                    Set.of(expected),
                    Scenario.of(ParkPermit.class, program)
                            .memoryModel(model)
                            .spuriousWakeups(false)
                            .explore(2)
                            .outcomes()
                            .keySet(),
                    model.name());
        }
    }
}
