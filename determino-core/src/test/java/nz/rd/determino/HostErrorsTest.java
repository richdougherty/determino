package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.release.HostErrors;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * An OutOfMemoryError or a StackOverflowError the host JVM throws is not a choice of the run's: a program that
 * handles one would read the host's stack depth or heap, and no schedule could replay that. The run ends
 * UNSUPPORTED at the handler instead. One made in the run is the program's to handle: its own {@code new}, an
 * injected fault, the run's collector.
 */
class HostErrorsTest {
    private static Scenario typical(Class<?> c, String... args) {
        return Scenario.main(c, args).memoryModel(MemoryModel.X86_64).edition(Edition.E2026_12_TYPICAL);
    }

    private static Outcome run(Scenario s) {
        return s.run(Oracle.usual());
    }

    private static void refusedHost(Outcome o, String kind) {
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.label());
        assertTrue(o.detail().contains(kind + " the host JVM threw"), o.detail());
        assertTrue(o.detail().contains("not modelled"), o.detail());
    }

    /**
     * The program's to handle, as on a JVM: an unbounded recursion is the program's bug whatever
     * the depth. The depth is the host's (8240 in one run, 7289 in the next): not pinned.
     */
    @Test
    void aStackOverflowErrorTheHostThrewIsTheProgramsToHandle() {
        Outcome o = run(typical(HostErrors.HostRecursion.class));
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        assertTrue(o.label().startsWith("overflowed at "), o.label());
    }

    /** Not as a PatternSyntaxException, which a regular expression compiled on a full stack throws. */
    @Test
    @Tag("reproducer")
    void anOverflowInsideAnUnsafeAccessIsAStackOverflowError() {
        Outcome o = run(typical(HostErrors.RecursionThroughUnsafe.class));
        assertEquals(java.util.Collections.nCopies(5, "java.lang.StackOverflowError"), o.output(), o.label());
    }

    @Test
    void anOutOfMemoryErrorTheHostThrewEndsTheRun() {
        Outcome o = run(typical(HostErrors.HostAllocation.class, "0"));
        refusedHost(o, "an OutOfMemoryError");
        assertTrue(o.detail().contains("heapSize(bytes)"), o.detail());
        assertEquals(java.util.List.of(), o.output());
    }

    @Test
    void anAllocationTheHeapHoldsIsNobodyElseSBusiness() {
        assertEquals("allocated 1048576 and 7", run(typical(HostErrors.BigEnoughAllocation.class, "1048576")).label());
    }

    @Test
    void oneTheProgramMakesIsItsOwn() {
        assertEquals(
                "caught: mine caught: mine too caught: a subclass cause: as a cause",
                run(typical(HostErrors.OwnErrors.class)).label());
    }

    @Test
    void oneTheRunInjectsIsTheProgramsToHandle() {
        // Within one departure: the stack overflow at work's entry, or the allocation failing, each caught.
        Scenario s = typical(HostErrors.Injected.class)
                .faults(1.0, "*", Fault.STACK_OVERFLOW, Fault.OUT_OF_MEMORY);
        java.util.Set<String> outcomes = s.explore(1, nz.rd.determino.run.Reduction.NONE)
                .outcomes()
                .keySet();
        assertTrue(outcomes.contains("caught StackOverflowError: injected by determino"), outcomes.toString());
        assertTrue(outcomes.contains("in work caught OutOfMemoryError: Java heap space (injected by determino)"), outcomes.toString());
        assertTrue(outcomes.contains("in work nothing failed 10"), outcomes.toString());
        // At main's own entry, nothing catches it: the run is THREW, as a JVM would die of it.
        assertTrue(outcomes.stream().anyMatch(o -> o.startsWith("THREW(main: java.lang.StackOverflowError: injected")), outcomes.toString());
    }

    @Test
    void oneTheRunsCollectorThrowsIsTheProgramsToHandle() {
        Scenario s = Scenario.main(HostErrors.HeapFull.class).preciseGc().heapSize(64 << 10);
        Outcome o = run(s);
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label() + " " + o.detail());
        assertEquals("caught: Java heap space", o.label());
    }

    @Test
    void aFinallyBlockRunsAndTheThreadDiesOfIt() {
        Outcome o = run(typical(HostErrors.FinallyOnly.class));
        assertEquals(Outcome.Kind.THREW, o.kind(), o.label());
        assertEquals(java.util.List.of("finally"), o.output());
    }

    @Test
    void aHandlerForOtherThingsIsNotTouched() {
        // Nothing catches it: the thread dies of it, as it would on a JVM.
        Outcome o = run(typical(HostErrors.OtherHandlerOnly.class));
        assertEquals(Outcome.Kind.THREW, o.kind(), o.label());
        assertTrue(o.label().startsWith("THREW(main: java.lang.StackOverflowError)"), o.label());
    }

    @Test
    void inAThreadTheProgramHandlesIt() {
        assertEquals(java.util.List.of("thread caught", "joined"), run(typical(HostErrors.InAThread.class)).output());
    }
}
