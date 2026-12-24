package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.StampedLockUpgrade;
import java.util.Set;
import nz.rd.determino.internal.engine.SystemProperties;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A gap in the JDK (21, and mainline as of 2026-12-22), which determino found running jcstress's StampedLock tests:
 * {@code StampedLock.tryConvertToWriteLock} has no store-store fence where it converts a read lock, as it has
 * everywhere else the write lock is taken. A guarded store may then be seen before the lock word's change, and an
 * optimistic reader validates a torn read. The JMM allows it, and so does what HotSpot emits for POWER ({@code isync}
 * after the compare-and-set) and for ARM64 without LSE atomics ({@code ldaxr; stlxr}, no barrier after). Not with them:
 * {@code casal} keeps its store before later ones. x86-64
 * and ARM32 have a full barrier there. Not seen on hardware, nor tried. If the JDK adds the fence, the first test fails on
 * that JDK: then only older ones have the gap.
 */
class StampedLockUpgradeTest {
    private static final Set<String> WHOLE = Set.of("0 0", "1 1", "invalid");

    private static Set<String> outcomes(String how, MemoryModel model) {
        Scenario s = Scenario.of(StampedLockUpgrade.class, how)
                .memoryModel(model)
                .treat(Treatment.UNDER_TEST, "java.util.concurrent.locks.*");
        SearchResult r = (model == MemoryModel.X86_64 ? s : s.loadBuffering())
                .search()
                .bound(3)
                .maxRuns(TestDepth.maxRuns(20_000))
                .threads(Runtime.getRuntime().availableProcessors())
                .run();
        assertTrue(r.complete() || TestDepth.smoke(), how + " under " + model + " took too many runs");
        return r.outcomes().keySet();
    }

    @ParameterizedTest
    @EnumSource(value = MemoryModel.class, names = {"JMM", "ARM64", "POWER"})
    void anOptimisticReadValidatesATornReadWhenAReadLockIsConverted(MemoryModel model) {
        assertTrue(TestDepth.smoke() || outcomes("fromReadLock", model).contains("1 0"), "torn under " + model);
    }

    @ParameterizedTest
    @EnumSource(value = MemoryModel.class, names = {"X86_64", "JMM", "ARM64", "ARM32", "POWER"})
    void theMissingFencePreventsIt(MemoryModel model) {
        assertTrue(WHOLE.containsAll(outcomes("fromReadLockFenced", model)));
        assertTrue(WHOLE.containsAll(outcomes("fromOptimisticStamp", model)), "fenced in the JDK");
    }

    @ParameterizedTest
    @EnumSource(value = MemoryModel.class, names = {"X86_64", "ARM32"})
    void notWhereAFullBarrierFollowsTheCompareAndSet(MemoryModel model) {
        assertTrue(WHOLE.containsAll(outcomes("fromReadLock", model)));
    }

    /** Nor on ARM64 with atomic instructions, as today's servers have: only older cores show it. */
    @Tag("reproducer")
    @Test
    void notOnArm64WithAtomicInstructions() {
        System.setProperty(SystemProperties.INTERNAL_ARM64_LSE, "true");
        try {
            assertTrue(WHOLE.containsAll(outcomes("fromReadLock", MemoryModel.ARM64)));
        } finally {
            System.clearProperty(SystemProperties.INTERNAL_ARM64_LSE);
        }
    }

    /** The shape by itself: a compare-and-set, then a plain store that a reader sees first. */
    @Tag("reproducer")
    @Test
    void inSmall() {
        assertTrue(TestDepth.smoke() || outcomes("small", MemoryModel.ARM64).contains("1 0"));
        assertTrue(TestDepth.smoke() || outcomes("small", MemoryModel.JMM).contains("1 0"));
        assertEquals(Set.of("0 0", "0 1", "1 1"), outcomes("smallFenced", MemoryModel.ARM64));
        assertEquals(Set.of("0 0", "0 1", "1 1"), outcomes("smallFenced", MemoryModel.JMM));
    }
}
