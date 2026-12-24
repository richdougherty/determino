package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.JdkSyncPublish;
import examples.jdk.MapPublish;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * A write before a {@code CountDownLatch}'s count-down is seen after its await. A blocking
 * {@code java.util.concurrent} class left outside is refused where the program reaches it, and the JDK policy always
 * fences what it does let through. So the latch is brought inside, where the edge is the AQS's own, and the write is
 * always seen; and left outside, the run says how to bring it in.
 */
class JdkFenceTest {

    /** As {@link LibRuns#outcomes}: a PRUNED run (a promise load buffering made and no thread kept) is no outcome. */
    private static Set<String> outcomes(Scenario s, int seeds) {
        return LibRuns.outcomes(s, seeds);
    }

    @Test
    void withTheLatchInsideTheWriteIsAlwaysSeenUnderArm() {
        assertEquals(Set.of("42"), outcomes(Scenario.of(JdkSyncPublish.class, "scenario", "read").memoryModel(MemoryModel.ARM64).treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY), 40));
    }

    @Test
    void withTheLatchInsideTheWriteIsAlwaysSeenUnderTheJmm() {
        assertEquals(Set.of("42"), outcomes(Scenario.of(JdkSyncPublish.class, "scenario", "read").memoryModel(MemoryModel.JMM).treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY), 40));
    }

    @Test
    void leftOutsideTheLatchIsRefused() {
        Outcome o = JdkGroups.outside(Scenario.of(JdkSyncPublish.class, "scenario", "read").memoryModel(MemoryModel.ARM64)).run(Oracle.usual());
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.label());
        assertTrue(o.detail().contains("treat(Treatment.UNDER_TEST, \"java.util.concurrent.CountDownLatch\")"), o.detail());
    }

    /**
     * Coverage probe R3: an object published through a real {@code ConcurrentHashMap} (non-blocking, so let
     * through as a call that may synchronise). The put and the get synchronise on a real JVM; under ARM the call's
     * full fence alone ordered only the caller's own accesses, and the reader saw the field stale ({@code 0}).
     */
    @Test
    void publishingThroughAJdkMapLeftOutsideIsSeen() {
        for (MemoryModel m : new MemoryModel[] {MemoryModel.ARM64, MemoryModel.JMM, MemoryModel.X86_64}) {
            Set<String> seen = outcomes(Scenario.of(MapPublish.class, "scenario").memoryModel(m), 300);
            assertTrue(Set.of("1", "none").containsAll(seen), m + ": " + seen);
        }
        Set<String> seen = outcomes(Scenario.of(MapPublish.class, "scenario").memoryModel(MemoryModel.ARM64)
                .treat(Treatment.UNDER_TEST, "java.util.concurrent.ConcurrentHashMap"), 300);
        assertTrue(Set.of("1", "none").containsAll(seen), "ARM, the map inside: " + seen);
    }
}
