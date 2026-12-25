package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.threads.ThreadRules;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** What {@link ThreadRules} does under determino is what it does on this JVM. */
@Tag("reproducer")
class ThreadRulesTest {
    static Stream<String> programs() {
        return Arrays.stream(ThreadRules.class.getDeclaredMethods())
                .filter(m -> Modifier.isPublic(m.getModifiers()) && m.getParameterCount() == 0)
                .map(Method::getName)
                .sorted();
    }

    @ParameterizedTest
    @MethodSource("programs")
    void aRuleOfThreadsIsTheJvms(String program) throws Exception {
        Method m = ThreadRules.class.getMethod(program);
        FutureTask<Object> onJvm = new FutureTask<>(() -> m.invoke(null));
        new Thread(onJvm, "main").start(); // Its own: some interrupt themselves.
        Object expected = onJvm.get(1, TimeUnit.MINUTES); // A program that can hang there fails here instead.
        for (MemoryModel model : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.X86_64, MemoryModel.ARM64}) {
            assertEquals(
                    "FINISHED " + expected,
                    Scenario.of(ThreadRules.class, program)
                            .memoryModel(model)
                            .run(Oracle.usual())
                            .toString(),
                    "under " + model);
        }
    }
}
