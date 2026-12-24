package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.threads.OrdinaryShapes;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.stream.Stream;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Ordinary tests, all right, finish with nothing to report, whatever the schedule and however strict the edition. A log
 * line and a pool left running ended as a deadlock once, and nothing here had that shape.
 */
class OrdinaryShapesTest {
    static Stream<String> shapes() {
        return Arrays.stream(OrdinaryShapes.class.getDeclaredMethods())
                .filter(m -> Modifier.isPublic(m.getModifiers()) && m.getParameterCount() == 0)
                .map(Method::getName)
                .sorted();
    }

    @ParameterizedTest
    @MethodSource("shapes")
    void finishes(String shape) {
        for (Edition edition : new Edition[] {Edition.E2026_12_TYPICAL, Edition.E2026_12_MAXIMAL}) {
            Scenario s = Scenario.of(OrdinaryShapes.class, shape).edition(edition).stepLimit(60_000);
            int finished = 0;
            for (int seed = 0; seed <= 4; seed++) {
                Outcome o = s.run(seed == 0 ? Oracle.usual() : Oracle.random(seed, 0.2));
                if (o.kind() == Outcome.Kind.PRUNED) {
                    continue; // The memory model gave a read a value that then wasn't written: no run of the program.
                }
                assertEquals(Outcome.Kind.FINISHED, o.kind(), () -> edition + ": " + o);
                assertTrue(o.label().endsWith("ok"), () -> edition + ": " + o);
                finished++;
            }
            assertTrue(finished > 0, edition + ": every run was discarded");
        }
    }
}
