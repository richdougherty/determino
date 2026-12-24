package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.ByteViews;
import examples.ReflectiveVarHandles;
import examples.VarHandleModes;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Test;

/** VarHandles on guest fields and arrays, each access mode, under the JMM. */
class VarHandleTest {
    private static Set<String> outcomes(String method, Object... args) {
        // LibRuns skips PRUNED runs (a promise load buffering made and no thread kept): no outcome of the program.
        return LibRuns.outcomes(Scenario.of(VarHandleModes.class, method, args).memoryModel(MemoryModel.JMM), 40);
    }

    @Test
    void releaseAcquireAndVolatilePublish() {
        assertEquals(Set.of("42"), outcomes("publish", "setRelease", "getAcquire"));
        assertEquals(Set.of("42"), outcomes("publish", "setVolatile", "getVolatile"));
    }

    @Test
    void plainAndOpaqueDoNotPublishEvenOnAVolatileField() {
        assertEquals(Set.of("0", "42"), outcomes("publish", "set", "get"));
        assertEquals(Set.of("0", "42"), outcomes("publish", "setOpaque", "getOpaque"));
        assertEquals(Set.of("0", "42"), outcomes("publish", "setRelease", "get"));
    }

    @Test
    void compareAndSetNeverLosesUpdatesAndSharesTheFieldsLocation() {
        assertEquals(Set.of("20"), outcomes("counter"));
    }

    @Test
    void constantBootstrapsFieldHandlesAreModelled() {
        assertEquals(Set.of("20"), outcomes("counterConstantBootstraps"));
    }

    @Test
    void arrayElementHandlesPublish() {
        assertEquals(Set.of("42"), outcomes("arrayPublish"));
    }

    @Test
    void byteViewsWork() {
        assertEquals("102030405060708 8 42", Scenario.of(ByteViews.class, "readAndWrite").run(Oracle.usual()).label());
    }

    /** The same answers as a plain JVM's. A float view kept an int argument's bits: 2 was 2.8E-45 (found by jcstress's tests). */
    @Test
    void argumentsAreWidenedToTheHandlesType() {
        String plain = examples.WidenedArguments.all();
        for (MemoryModel model : MemoryModel.values()) {
            assertEquals(
                    plain,
                    Scenario.of(examples.WidenedArguments.class, "all").memoryModel(model).run(Oracle.usual()).label(),
                    model.toString());
        }
    }

    /** The same as a plain JVM's: a char read as an int failed with a ClassCastException. */
    @Test
    void resultsAreWidenedToTheCallersType() {
        assertEquals(
                examples.WidenedArguments.results(),
                Scenario.of(examples.WidenedArguments.class, "results").run(Oracle.usual()).label());
    }

    /** Reflection and method handles widen what they read and write as a plain JVM's do, and refuse to narrow it. */
    @Test
    void reflectionAndMethodHandlesWidenAsJavaDoes() throws Throwable {
        String plain = examples.WidenedReflection.run();
        for (MemoryModel model : MemoryModel.values()) {
            assertEquals(
                    plain,
                    Scenario.of(examples.WidenedReflection.class, "run").memoryModel(model).run(Oracle.usual()).label(),
                    model.toString());
        }
    }

    @Test
    void varHandlesMadeThroughAMethodHandleToFindVarHandleWork() {
        assertEquals("count=2 cas=true total=5", Scenario.of(ReflectiveVarHandles.class, "run").run(Oracle.usual()).label());
    }
}
