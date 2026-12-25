package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.memory.SharedNumber;
import examples.memory.SharedNumberElsewhere;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Stream;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * However a program reads and writes what its threads share, a search sees the two steps, and finds the update that is lost
 * between them. (A {@code VarHandle} in an interface's method had no steps, so nothing was lost.)
 */
@Tag("reproducer")
class EveryRouteTest {
    static Stream<Arguments> routes() {
        return Stream.of(SharedNumber.class, SharedNumberElsewhere.class)
                .flatMap(c -> Arrays.stream(c.getDeclaredMethods())
                        .filter(m -> Modifier.isPublic(m.getModifiers())
                                && m.getParameterCount() == 0
                                && m.getReturnType() == String.class)
                        .map(Method::getName)
                        .sorted()
                        .map(name -> Arguments.of(c, name)));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("routes")
    void anUpdateCanBeLostByEveryRoute(Class<?> program, String route) throws Exception {
        assertEquals(
                Set.of("1", "2"),
                Scenario.of(program, route)
                        .edition(Edition.E2026_12_TYPICAL)
                        .search()
                        .reduction(Reduction.NEEDED_DEPARTURES)
                        .bound(1)
                        .maxRuns(5_000)
                        .run()
                        .outcomes()
                        .keySet());
    }
}
