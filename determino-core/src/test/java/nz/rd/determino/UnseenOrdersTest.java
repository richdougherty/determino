package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.UnseenOrders;
import examples.jdk.ArrayCopies;
import examples.memory.ChoiceThenEffect;
import java.util.Set;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Search;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A search that makes only the runs with needed departures finds what one that makes every run does, where the order shows
 * only in what a thread does after its step ({@code Engine.Spi.unseen}): the step it was passed over at told of none.
 */
@Tag("reproducer")
class UnseenOrdersTest {
    @ParameterizedTest
    @ValueSource(strings = {
        "threadNames",
        "threadNamesLater",
        "threadIds",
        "threadOfAClass",
        "daemon",
        "handler",
        "group",
        "startedCount",
        "hash",
        "toStringOfALock",
        "loader"
    })
    void noOutcomeIsLost(String program) {
        Scenario s = Scenario.of(UnseenOrders.class, program);
        for (int bound = 1; bound <= 2; bound++) {
            SearchResult all = s.search().bound(bound).reduction(Reduction.NONE).run();
            SearchResult needed = s.search().bound(bound).run();
            assertTrue(all.complete() && needed.complete());
            Set<String> found = all.outcomes().keySet();
            assertTrue(found.size() > 1, () -> "one outcome alone: " + found);
            assertEquals(found, needed.outcomes().keySet(), "at bound " + bound);
        }
    }

    /**
     * A copy of one of the JDK's classes copies arrays with {@code System.arraycopy} and {@code Arrays.copyOf}, the JVM's, as
     * part of the step before: {@code ArrayList.add} read the elements where another thread's {@code set} wrote one, unsaid.
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "sort, add",
        "set, add",
        "set, remove",
        "set, insert",
        "set, addAll",
        "set, toArray",
        "set, a part removed",
        "deque",
        "heap",
        "vector"
    })
    void norWhereAListCopiesItsArray(String program) {
        Scenario s = Scenario.of(ArrayCopies.class, "run", program)
                .edition(Edition.E2026_12_MAXIMAL)
                .treat(Treatment.UNDER_TEST, "java.util.*");
        for (int bound = 1; bound <= 2; bound++) {
            SearchResult all = s.search().bound(bound).reduction(Reduction.NONE).run();
            SearchResult needed = s.search().bound(bound).run();
            assertTrue(all.complete() && needed.complete());
            assertTrue(all.outcomes().size() > 1, () -> "one outcome alone: " + all.outcomes().keySet());
            assertEquals(all.outcomes().keySet(), needed.outcomes().keySet(), "at bound " + bound);
        }
    }

    /** The same where memory is weak: the threads' numbers, a hash and a loader's writes. */
    @ParameterizedTest
    @EnumSource(value = MemoryModel.class, names = {"X86_64", "ARM64", "JMM"})
    void norUnderAMemoryModel(MemoryModel model) {
        for (String program : new String[] {"threadNamesLater", "hash", "loader"}) {
            Scenario s = Scenario.of(UnseenOrders.class, program).memoryModel(model);
            assertEquals(
                    s.search().bound(1).reduction(Reduction.NONE).run().outcomes().keySet(),
                    s.search().bound(1).run().outcomes().keySet(),
                    program);
        }
    }

    /**
     * Nor by a search with no bound, whose sleep sets go by what a step did as well: one that isn't the usual step, which
     * the program's third thread makes tell. On several threads it finds the same by the same runs.
     */
    @Test
    void norWithNoBound() {
        Scenario s = Scenario.of(UnseenOrders.class, "numberThatAThirdSees");
        SearchResult two = s.search().bound(2).reduction(Reduction.NONE).run();
        SearchResult all = s.search().run();
        assertTrue(two.complete() && all.complete());
        assertEquals(Set.of("0", "1", "2"), two.outcomes().keySet());
        assertEquals(two.outcomes().keySet(), all.outcomes().keySet());
        SearchResult onFour = s.search().threads(4).run();
        assertEquals(all.outcomes().keySet(), onFour.outcomes().keySet());
        assertEquals(all.runs(), onFour.runs());
    }

    /** Nor where a step has a choice of its own (which write it reads, whether it fails), and what follows, untold, depends on it. */
    @ParameterizedTest
    @CsvSource({
        "numberAfterAStaleRead, JMM",
        "numberAfterAStaleRead, ARM64",
        "numberAfterAWeakFailure, JMM",
        "numberAfterAWeakFailure, ARM64"
    })
    void norAfterAStepThatMayGoAnotherWay(String program, MemoryModel model) {
        Search search = Scenario.of(UnseenOrders.class, program).memoryModel(model).search().bound(2);
        SearchResult needed = search.run();
        assertTrue(needed.complete());
        assertEquals(Set.of("none Thread-0", "Thread-0 Thread-1", "Thread-1 Thread-0"), needed.outcomes().keySet());
        assertEquals(search.reduction(Reduction.NONE).run().outcomes().keySet(), needed.outcomes().keySet());
    }

    /** The same of every such effect we know, by the reader alone and by both threads. */
    @ParameterizedTest
    @CsvSource({
        "thread name",
        "thread id",
        "thread started",
        "hash",
        "text",
        "random",
        "uuid",
        "math",
        "group",
        "set daemon",
        "is daemon",
        "set name",
        "loads"
    })
    void norAnyEffectAfterAStepThatMayGoAnotherWay(String effect) {
        for (String choice : new String[] {"stale read", "weak failure"}) {
            for (boolean both : new boolean[] {false, true}) {
                Search search = Scenario.of(ChoiceThenEffect.class, "run", choice, effect, both)
                        .memoryModel(MemoryModel.JMM)
                        .search()
                        .bound(2);
                SearchResult needed = search.run(), all = search.reduction(Reduction.NONE).run();
                assertTrue(needed.complete() && all.complete());
                assertTrue(all.outcomes().size() > 1, all::summary);
                assertEquals(all.outcomes().keySet(), needed.outcomes().keySet(), choice + (both ? ", both" : ""));
            }
        }
    }

    /**
     * Accepted: an object's identity hash goes by which thread used it first, and that is told only when the hash is
     * taken. A JVM's is any number at all, and no search tries them all, so one that another order would give is no loss.
     * A search that checks the runs it prunes does notice.
     */
    @Test
    void anIdentityHashByAnotherFirstUserMayBeMissed() {
        Search search = Scenario.of(UnseenOrders.class, "hashOfALockTwoTook", "A", "B").search().bound(1);
        if ("checked".equals(System.getProperty("determino.internal.searchForesight"))) {
            assertThrows(AssertionError.class, search::run);
        } else {
            assertEquals(1, search.run().outcomes().size());
        }
        assertEquals(2, search.reduction(Reduction.NONE).run().outcomes().size());
    }
}
