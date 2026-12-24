package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.InterruptedCopies;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A thread waiting inside a THREAD_SAFE copy ({@code LinkedBlockingQueue.take} on an empty queue,
 * {@code ArrayBlockingQueue.put} on a full one, a contended {@code ReentrantLock.lockInterruptibly}) and interrupted
 * by another throws {@code InterruptedException} with its interrupt status cleared, as on a JVM; the interrupter's own
 * status is untouched. The copy's park and the thread's interrupt status are the run's ({@code CopyBlocking}).
 */
class InterruptedCopiesTest {
    private static final String CLEARED = "InterruptedException, interrupted=false; main interrupted=false";
    private static final String BEFORE = "interrupt before; " + CLEARED;
    private static final String WHILE_WAITING = "interrupt not before; " + CLEARED;

    private static Scenario of(String method) {
        return Scenario.of(InterruptedCopies.class, method);
    }

    /** Guided: the usual run interrupts {@code t} before it calls, and the call throws at once. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"take", "putOnAFullQueue", "lockInterruptibly"})
    void anInterruptBeforeTheCallThrowsWithTheStatusCleared(String method) {
        Outcome o = of(method).run(Oracle.usual());
        assertEquals(BEFORE, o.label(), o.toString());
    }

    /** Guided: {@code t} runs until it blocks inside the copy's call, then {@code main} interrupts it. */
    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "take, LinkedBlockingQueue.take",
        "putOnAFullQueue, ArrayBlockingQueue.put",
        "lockInterruptibly, ReentrantLock.lockInterruptibly"
    })
    void anInterruptWhileWaitingInsideTheCopyWakesItWithTheStatusCleared(String method, String call) {
        Script script = new Script().runUntilBlocked("t", Script.under(call)).runToEnd("main");
        Outcome o = of(method).run(script);
        script.assertFinished(); // t was blocked inside the call when main went on.
        assertEquals(WHILE_WAITING, o.label(), o.toString());
    }

    /** No schedule within three departures (the search is complete there) gives anything else. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"take", "putOnAFullQueue", "lockInterruptibly"})
    void everyScheduleGivesTheInterruptedExceptionWithTheStatusCleared(String method) {
        SearchResult r = of(method).explore(3, Reduction.NEEDED_DEPARTURES);
        assertTrue(r.complete(), r.summary());
        assertEquals(Set.of(BEFORE, WHILE_WAITING), r.outcomes().keySet(), r.summary());
        assertTrue(r.runs() < 50, r.summary()); // A handful today: a blow-up here is a slowdown.
    }

}
