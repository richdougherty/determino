package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.SharedText;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Builders, matchers and iterators that aren't of a collection of the run's: their use by two threads at once is reported. */
class SharedTextTest {
    private static SearchResult search(Scenario s) {
        SearchResult r = s.search().bound(1).reduction(Reduction.NEEDED_DEPARTURES).run();
        assertTrue(r.complete(), r.summary());
        return r;
    }

    @ParameterizedTest
    @CsvSource({
        "appends, StringBuilder",
        "field, StringBuilder",
        "parameter, StringBuilder",
        "sequence, StringBuilder",
        "joined, StringBuilder",
        "copied, StringBuilder",
        "given, StringBuilder",
        "matcher, Matcher",
        "tail, StringBuilder",
        "listIterator, ListItr",
        "arrayIterator, ArrayItr",
        "streamIterator, Adapter",
        "tokens, StringTokenizer",
        "reference, StringBuilder",
    })
    @Tag("reproducer")
    void isReported(String method, String of) {
        Outcome o = Scenario.of(SharedText.class, method).run(Oracle.usual());
        assertEquals(Outcome.Kind.CONCURRENT_USE, o.kind(), o.toString());
        assertTrue(o.detail().contains(of) && o.detail().contains(", which isn't thread-safe"), o.detail());
    }

    @ParameterizedTest
    @ValueSource(strings = {"locked", "handedOver", "readByBoth", "eachItsOwn"})
    void isNotReportedWhereItIsOrderedOrOnlyRead(String method) {
        for (Outcome o : search(Scenario.of(SharedText.class, method)).outcomes().values()) {
            assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        }
    }

    /** With the check off for the class, each call is a step on the object: a search has them in either order. */
    @Test
    void isSearchedWithTheCheckOff() {
        Scenario s = Scenario.of(SharedText.class, "appends")
                .with(Option.CONCURRENT_USE, "java.lang.StringBuilder", Treatment.ConcurrentUse.EXPLORED);
        assertEquals(Set.of("ab", "ba"), search(s).outcomes().keySet());
    }
}
