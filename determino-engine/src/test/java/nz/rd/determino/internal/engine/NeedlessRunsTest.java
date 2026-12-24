package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** {@link Explorer.Setup#finishes}: a search that finishes the runs it prunes notices what the program's steps don't tell. */
@Tag("reproducer")
class NeedlessRunsTest {
    private static final Object NEXT = new Op.Ordering("next number");

    /** Two threads that each step on something of their own, then take a number with no step; it is said of that if {@code tells}. */
    private static Body numbers(boolean tells) {
        return main -> {
            int[] next = {0}, got = new int[2];
            Ctx[] threads = new Ctx[2];
            for (int t = 0; t < 2; t++) {
                int me = t;
                threads[t] = main.spawn("t" + t, c -> {
                    c.step(Op.change("write", "own " + me));
                    if (tells) {
                        c.engine().unseen(Op.change("take a number", NEXT));
                    }
                    got[me] = next[0]++;
                    c.step(Op.change("write", "own " + me));
                });
            }
            for (Ctx t : threads) {
                main.await(Op.use("join", "thread " + t.id()), () -> main.ended(t), Engine.NEVER);
            }
            main.emit(got[0] + " " + got[1]);
        };
    }

    private static Explorer.Setup search(boolean tells, int threads, int bound) {
        return Explorer.of(numbers(tells)).bound(bound).threads(threads).finishes(false);
    }

    @ParameterizedTest
    @CsvSource({"1, 1", "1, 4", "2, 1", "2147483647, 1", "2147483647, 4"})
    void aRunLikeNoOtherIsNoticed(int bound, int threads) {
        SearchResult lost = search(false, threads, bound).run();
        assertTrue(lost.complete());
        assertEquals(1, lost.outcomes().size()); // Which is why the search has to be told.
        AssertionError e = assertThrows(AssertionError.class, () -> search(false, threads, bound).finishes(true).run());
        assertTrue(e.getMessage().contains("ends as no other does"), e.getMessage());
    }

    /** With all told, nothing is lost or noticed, and the search counts what it counts without. */
    @ParameterizedTest
    @CsvSource({"1, 1", "1, 4", "2, 1", "2147483647, 1", "2147483647, 4"})
    void theResultIsAsWithout(int bound, int threads) {
        SearchResult without = search(true, threads, bound).run(), with = search(true, threads, bound).finishes(true).run();
        assertEquals(2, with.outcomes().size());
        assertEquals(Set.copyOf(without.outcomes().keySet()), Set.copyOf(with.outcomes().keySet()));
        assertEquals(without.runs(), with.runs());
        assertEquals(without.pruned(), with.pruned());
    }
}
