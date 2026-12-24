package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Thread.Builder (ofPlatform / ofVirtual) makes the run's threads. */
class ThreadBuildersTest {
    @Test
    void buildersAndTheirFactoriesMakeTheRunsThreads() {
        assertEquals("a w-7/d w-8/d pool-0/d v/d 6",
                Scenario.of(examples.Builders.class, "threads").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).run(Oracle.usual()).label());
    }

    /** The run's builders are of the run's own Thread.Builder: a cast to it, which javac makes here, holds. */
    @Test
    @Tag("reproducer")
    void aBuilderKeptInACollectionIsCast() {
        assertEquals("started", Scenario.of(examples.Builders.class, "kept").run(Oracle.usual()).label());
    }

    @Test
    void aBuilderIsMadeAndUsedByMethodReferences() {
        assertEquals("m true true", Scenario.of(examples.Builders.class, "references").run(Oracle.usual()).label());
    }

    @Test
    void aBuilderIsFoundByReflection() {
        assertEquals("r true", Scenario.of(examples.Builders.class, "reflected").run(Oracle.usual()).label());
    }

    /** They were the JDK's own, whose threads the run doesn't see: it ended LOST_CONTROL. */
    @Test
    @Tag("reproducer")
    void aBuilderIsFoundByMethodHandles() throws Throwable {
        String jvm = examples.Builders.handles();
        assertEquals(jvm, Scenario.of(examples.Builders.class, "handles").run(Oracle.usual()).label());
    }
}
