package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.Defaults;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import nz.rd.determino.internal.engine.Body;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.engine.Swaps;
import nz.rd.determino.internal.engine.toy.Toy;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Neighbouring steps that say they have nothing to do with each other are swapped, and nothing may come of it: {@link Swaps}. */
class SwapsTest {
    /** Examples in which something may, and why. */
    private static final Map<String, String> KNOWN = Map.of(
            "examples.Stalling.realMonitor", "a thread stands on a monitor of the JVM's, for as long as the watchdog lets it",
            "examples.spin.WriteSpins.handshake", "whether a spinner stands aside goes by its past: one idle turn more or less",
            "examples.UnseenOrders.handler", "a thread that ends once main has returned looks for shutdown hooks, a step more",
            "examples.juc.ExecutorProbe.pool", "the same",
            "examples.juc.TimedInvokes.virtual", "the same",
            "examples.JdbcDrivers.networkTimeout", "the same",
            "examples.net.AsyncRefusals.sockets", "the same");

    /** What two threads share without saying so: the thread that reads it is told of nothing. */
    private static Body sharing(boolean told) {
        return main -> {
            int[] shared = new int[2];
            var a = main.spawn("a", c -> {
                c.step(told ? Op.change("set", shared) : Op.change("set", "something else"));
                shared[0] = 1;
            });
            var b = main.spawn("b", c -> {
                c.step(told ? Op.use("read", shared) : Op.use("read", "another thing"));
                shared[1] = shared[0];
            });
            Toy.join(main, a);
            Toy.join(main, b);
            main.emit("" + shared[1]);
        };
    }

    private static List<Swaps.Found> found(Body program) {
        return IntStream.range(0, 500)
                .mapToObj(seed -> Swaps.of(program, c -> c, seed, 10))
                .flatMap(r -> r.found().stream())
                .toList();
    }

    @Test
    void stepsThatShareSomethingAndDontSaySoAreFound() {
        List<Swaps.Found> found = found(sharing(false));
        assertFalse(found.isEmpty());
        assertTrue(found.get(0).difference().startsWith("ended "), found.toString());
        assertEquals(List.of(), found(sharing(true)));
    }

    /** What found that a read of {@code System.out} said nothing. */
    @Test
    @Tag("reproducer")
    void aPrintIsNotSwappedWithTheSettingOfOut() {
        Scenario s = Scenario.of(Defaults.class, "out");
        for (int seed = 0; seed < 10; seed++) {
            assertEquals(List.of(), Swaps.of(s.body(), s::configure, seed, 20).found());
        }
    }

    @Test
    @Tag("slow")
    void noExampleHasStepsThatShareSomethingAndDontSaySo() throws Exception {
        Set<String> found = SameStepsTest.examples().entrySet().parallelStream()
                .filter(e -> !KNOWN.containsKey(e.getKey()))
                .flatMap(e -> {
                    Method m = e.getValue();
                    Scenario s = Scenario.of(m.getDeclaringClass(), m.getName())
                            .memoryModel(MemoryModel.SEQUENTIAL)
                            .stepLimit(3000);
                    return Swaps.of(s.body(), s::configure, 7, 6).found().stream().map(f -> e.getKey() + ": " + f);
                })
                .collect(Collectors.toSet());
        assertEquals(Set.of(), found);
    }
}
