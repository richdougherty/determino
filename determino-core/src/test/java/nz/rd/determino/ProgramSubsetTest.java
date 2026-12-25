package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.subset.OwnErrors;
import examples.subset.Requests;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Treatments over the program's own classes: a subset explored, the
 * rest run as atomic calls; a NOT_THREAD_SAFE claim checked; the refusals; and each hook kind such a class keeps (a
 * thread it starts, a monitor it waits on, a file it writes, a loop that spins).
 */
class ProgramSubsetTest {
    private static final String SERVICE = "examples.subset.Service";
    private static final String CACHE = "examples.subset.cache.**";

    private static Scenario of(String method) {
        return Scenario.of(Requests.class, method);
    }

    private static SearchResult explore(Scenario s) {
        return s.explore(2, Reduction.NEEDED_DEPARTURES);
    }

    @Test
    void underTestBothRacesAreFound() {
        Set<String> found = explore(of("twoRequests")).outcomes().keySet();
        assertTrue(found.contains("loads=2 requests=2"), found.toString()); // The cache's: both missed.
        assertTrue(found.contains("loads=1 requests=1"), found.toString()); // The service's: a lost update.
    }

    /** The service trusted: its own lost update is gone, the cache's race is still found, and in fewer runs. */
    @Test
    void aThreadSafeServiceKeepsTheCachesRaceInFewerRuns() {
        // Where stores are buffered: in sequential order there are too few steps to save for the count to tell.
        Scenario requests = of("twoRequests").memoryModel(MemoryModel.X86_64);
        SearchResult all = explore(requests);
        SearchResult subset = explore(requests.treat(Treatment.THREAD_SAFE, SERVICE).treat(Treatment.UNDER_TEST, CACHE));
        Set<String> found = subset.outcomes().keySet();
        assertTrue(found.contains("loads=2 requests=2"), found.toString());
        assertTrue(found.stream().allMatch(o -> o.endsWith("requests=2")), found.toString());
        assertTrue(subset.runs() < all.runs(), subset.runs() + " runs, against " + all.runs());
    }

    /** The cache trusted: its race is gone, the service's lost update is still found. */
    @Test
    void aThreadSafeCacheHidesItsOwnRaceOnly() {
        Set<String> found = explore(of("twoRequests").treat(Treatment.THREAD_SAFE, CACHE)).outcomes().keySet();
        assertTrue(found.stream().allMatch(o -> o.startsWith("loads=1 ")), found.toString());
        assertTrue(found.contains("loads=1 requests=1"), found.toString());
    }

    @Test
    void aNotThreadSafeServiceUsedByTwoThreadsAtOnceIsAClaimBroken() {
        Outcome o = of("twoRequests").treat(Treatment.NOT_THREAD_SAFE, SERVICE).run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
        assertTrue(o.detail().contains("a examples.subset.Service, which the scenario treats as NOT_THREAD_SAFE (a claim"
                + " this use breaks, not a proven bug)"), o.detail());
        assertTrue(o.detail().contains("Service.handle on thread \"a\""), o.detail());
    }

    /** The check off everywhere ({@code concurrentUse(**)=EXPLORED}) but for a class named REPORTED: on for it. */
    @Test
    void aReportedRuleKeepsTheCheckOnWhereTheRestIsExplored() {
        Outcome o = of("twoRequests")
                .with(Option.CONCURRENT_USE, "**", Treatment.ConcurrentUse.EXPLORED)
                .treat(Treatment.NOT_THREAD_SAFE, SERVICE)
                .run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
    }

    @Test
    void aNotThreadSafeServiceUsedInOrderIsNotReported() {
        Set<String> found = explore(of("orderedRequests").treat(Treatment.NOT_THREAD_SAFE, SERVICE)).outcomes().keySet();
        assertEquals(Set.of("loads=1 requests=2"), found);
    }

    @Test
    void aProgramClassCantBeStatelessByName() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> of("twoRequests").treat(Treatment.STATELESS, SERVICE).run(Oracle.usual()));
        assertTrue(e.getMessage().startsWith("state(examples.subset.Service)=HOST is refused: examples.subset.Service"
                + " is the program's own class"), e.getMessage());
    }

    @Test
    void aRunValueNoProgramClassCanTakeIsRefused() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> of("twoRequests").with(Option.STATE, Treatment.State.HOST).run(Oracle.usual()));
        assertTrue(e.getMessage().startsWith("state=HOST for the run is refused: a program class is the program's own"
                + " class"), e.getMessage());
    }

    /**
     * An access-level option given a class exactly that isn't stepped inside would change nothing, as the machine sees no
     * access in it: refused before the run. It was a silent no-op.
     */
    @Test
    void aScopedAnomalyOnAnAtCallsClassIsRefused() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> of("twoRequests").treat(Treatment.THREAD_SAFE, SERVICE).hoistedReads(SERVICE).run(Oracle.usual()));
        assertTrue(e.getMessage().startsWith("hoistedReads(examples.subset.Service)=true is refused: examples.subset.Service"
                + " is THREAD_SAFE (steps=AT_CALLS)"), e.getMessage());
        e = assertThrows(
                IllegalArgumentException.class,
                () -> of("twoRequests")
                        .treat(Treatment.THREAD_SAFE, SERVICE)
                        .memoryModel(SERVICE, MemoryModel.SEQUENTIAL)
                        .run(Oracle.usual()));
        assertTrue(e.getMessage().startsWith("memoryModel(examples.subset.Service)=SEQUENTIAL is refused"), e.getMessage());
        // A pattern applies to the classes it names that are stepped inside.
        assertEquals(Outcome.Kind.FINISHED, of("twoRequests")
                .treat(Treatment.THREAD_SAFE, SERVICE)
                .hoistedReads("examples.subset.**")
                .memoryModel("examples.subset.**", MemoryModel.SEQUENTIAL)
                .run(Oracle.usual())
                .kind());
    }

    /** A scope of the memory model may only make fields stronger: SEQUENTIAL, or the run's model. */
    @Test
    void aScopedMemoryModelWeakerThanTheRunsIsRefused() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> of("twoRequests")
                        .memoryModel(MemoryModel.X86_64)
                        .memoryModel("examples.subset.**", MemoryModel.JMM)
                        .run(Oracle.usual()));
        assertTrue(e.getMessage().startsWith("memoryModel(examples.subset.**)=JMM is refused: a scope may only make"
                + " fields stronger"), e.getMessage());
        assertEquals(Outcome.Kind.FINISHED, of("twoRequests")
                .memoryModel(MemoryModel.X86_64)
                .memoryModel("examples.subset.**", MemoryModel.SEQUENTIAL)
                .memoryModel(SERVICE, MemoryModel.X86_64)
                .run(Oracle.usual())
                .kind());
    }

    /** A pattern applies where it can: STATELESS's state=HOST to no program class, the rest where they can. */
    @Test
    void aStatelessPatternSkipsWhatItCantBe() {
        Set<String> found = explore(of("twoRequests").treat(Treatment.STATELESS, CACHE)).outcomes().keySet();
        assertTrue(found.stream().allMatch(o -> o.startsWith("loads=1 ")), found.toString());
    }

    @Test
    void theEntryClassMustTakeSteps() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> of("twoRequests").treat(Treatment.THREAD_SAFE, "examples.subset.**").run(Oracle.usual()));
        assertEquals("examples.subset.Requests is the run's entry class, and is THREAD_SAFE (steps=AT_CALLS): the run's"
                + " first thread must take steps. Treat it UNDER_TEST", e.getMessage());
    }

    @Test
    void oneOptionRefinesAPreset() {
        Scenario s = of("twoRequests")
                .treat(Treatment.NOT_THREAD_SAFE, SERVICE)
                .with(Option.CONCURRENT_USE, SERVICE, Treatment.ConcurrentUse.EXPLORED);
        Set<String> found = explore(s).outcomes().keySet();
        assertTrue(found.stream().noneMatch(o -> o.startsWith(Outcome.Kind.CONCURRENT_USE.name())), found.toString());
    }

    @Test
    void describeSaysEachTreatmentRule() {
        String d = of("twoRequests")
                .treat(Treatment.THREAD_SAFE, "examples.subset.cache.**")
                .treat(Treatment.NOT_THREAD_SAFE, SERVICE)
                .with(Option.CONCURRENT_USE, SERVICE, Treatment.ConcurrentUse.EXPLORED)
                .describe();
        assertTrue(d.contains(" treat(examples.subset.cache.**)=THREAD_SAFE state(examples.subset.Service)=PER_RUN"
                + " steps(examples.subset.Service)=AT_CALLS ordering(examples.subset.Service)=NONE"
                + " concurrentUse(examples.subset.Service)=EXPLORED"), d);
    }

    @Test
    void theRulesAreTheProgramsKey() {
        Scenario s = of("twoRequests");
        assertTrue(s.program != s.treat(Treatment.THREAD_SAFE, SERVICE).program);
        assertEquals(
                s.treat(Treatment.THREAD_SAFE, SERVICE).program.rewriting,
                s.treat(Treatment.THREAD_SAFE, SERVICE).program.rewriting);
    }

    // The hook kinds a class not stepped inside keeps.

    /** A thread it starts is the run's; its monitor and wait are the run's, a step each where they block. */
    @Test
    void aThreadSafeWorkerStartsThreadsAndWaitsAsTheRunSays() {
        Set<String> found = explore(of("startsAndWaits").treat(Treatment.THREAD_SAFE, "examples.subset.Worker"))
                .outcomes().keySet();
        assertEquals(Set.of("got=2"), found);
    }

    @Test
    void aThreadSafeWorkersFileIsTheRunsDisk() {
        Outcome o = of("writesAFile").treat(Treatment.THREAD_SAFE, "examples.subset.Worker").run(Oracle.usual());
        assertEquals("read=hello", o.label(), o.toString());
    }

    @Test
    void aSpinWaitInAThreadSafeWorkerIsAStep() {
        Outcome o = of("spinWaits").treat(Treatment.THREAD_SAFE, "examples.subset.Worker").run(Oracle.usual());
        assertEquals("released", o.label(), o.toString());
    }

    @Test
    void aBareSpinInAThreadSafeWorkerEndsTheRunNamingItsTreatment() {
        Outcome o = of("spins").treat(Treatment.THREAD_SAFE, "examples.subset.Worker").run(Oracle.usual());
        assertEquals(Outcome.Kind.LOST_CONTROL, o.kind(), o.toString());
        assertTrue(o.detail().startsWith("a loop at Worker.spinUntilReleased:"), o.detail());
        assertTrue(o.detail().contains("examples.subset.Worker is THREAD_SAFE (steps=AT_CALLS)"), o.detail());
    }

    /** An error that the library itself makes is the run's, whatever its code's steps: not the host JVM's heap giving out. */
    @Test
    @Tag("reproducer")
    void anOutOfMemoryErrorOfTheLibrarysOwnIsCaughtAsOnAJvm() {
        Scenario s = Scenario.of(OwnErrors.class, "caught");
        assertEquals(OwnErrors.caught(), s.run(Oracle.usual()).label());
        assertEquals(
                OwnErrors.caught(),
                s.treat(Treatment.THREAD_SAFE, "examples.subset.OwnErrors$Library")
                        .run(Oracle.usual())
                        .label());
    }
}
