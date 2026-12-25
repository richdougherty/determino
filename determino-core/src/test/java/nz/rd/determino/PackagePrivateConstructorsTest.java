package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.PackagePrivateConstructors;
import java.util.concurrent.CancellationException;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The run's copy of a JDK class makes an object by a constructor that only the class's own package may call, as the
 * JDK's does. JDK 25's {@code CompletableFuture} makes the {@link CancellationException} it throws from {@code get} and
 * {@code join} by such a one: in a run they threw an {@code IllegalAccessError}.
 */
class PackagePrivateConstructorsTest {
    @Tag("reproducer")
    @ParameterizedTest
    @ValueSource(
            strings = {
                "get",
                "getWithATimeout",
                "join",
                "getNow",
                "dependent",
                "completedWithNoCause",
                "waiting",
                "missingBundle",
                "primitiveInTheWay",
                "noTasks"
            })
    void aRunThrowsWhatAJvmDoes(String method) throws Exception {
        var m = PackagePrivateConstructors.class.getMethod(method);
        Object jvm = m.invoke(null);
        for (long seed = 1; seed <= 5; seed++) {
            Outcome o = Scenario.of(PackagePrivateConstructors.class, method)
                    .stepLimit(50_000)
                    .run(Oracle.random(seed, 0.1));
            assertEquals(jvm, o.label(), () -> o.toString());
        }
    }
}
