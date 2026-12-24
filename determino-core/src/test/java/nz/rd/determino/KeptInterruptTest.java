package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.spin.KeptInterrupt;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A loop whose wait is interrupted at once, and which interrupts its thread again, is a wait: time passes for the others.
 * Hardly any time passed (a microsecond a step), and the run ended at the step limit.
 */
class KeptInterruptTest {
    @ParameterizedTest
    @CsvSource({"sleeping, stopped", "joining, stopped", "waiting, stopped", "counting, 500 turns"})
    @Tag("reproducer")
    void timePasses(String method, String says) {
        for (Oracle oracle : new Oracle[] {Oracle.usual(), Oracle.random(1, 0.3)}) {
            Outcome o = Scenario.of(KeptInterrupt.class, method).stepLimit(20_000).run(oracle);
            assertEquals(says, o.label(), o::toString);
        }
    }
}
