package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.files.PathRules;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import java.util.stream.Stream;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** What {@link PathRules} does under determino is what it does on this JVM. */
@Tag("reproducer")
@EnabledOnOs(OS.LINUX)
class PathRulesTest {
    static Stream<String> programs() {
        return Arrays.stream(PathRules.class.getDeclaredMethods())
                .filter(m -> Modifier.isPublic(m.getModifiers()) && m.getParameterCount() == 0)
                .map(Method::getName)
                .sorted();
    }

    @ParameterizedTest
    @MethodSource("programs")
    void aRuleOfPathsIsTheJvms(String program) throws Exception {
        Method m = PathRules.class.getMethod(program);
        FutureTask<Object> onJvm = new FutureTask<>(() -> m.invoke(null));
        onJvm.run();
        for (MemoryModel model : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.X86_64}) {
            assertEquals(
                    "FINISHED " + onJvm.get(),
                    Scenario.of(PathRules.class, program)
                            .memoryModel(model)
                            .run(Oracle.usual())
                            .toString(),
                    "under " + model);
        }
    }
}
