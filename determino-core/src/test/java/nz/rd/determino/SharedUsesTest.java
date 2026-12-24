package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.jdk.SharedUses;
import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/** Each way of using a shared object while another thread changes it: none goes by without a word. */
class SharedUsesTest {
    /** Reported as a concurrent use, or found in both orders. */
    @Test
    void aSearchReportsEachUseOrFindsBothOrders() {
        List<String> silent = new ArrayList<>();
        for (String row : SharedUses.names()) {
            SearchResult r = Scenario.of(SharedUses.class, "run", row).search().bound(1).run();
            boolean told = r.outcomes().values().stream().anyMatch(o -> o.kind() == Outcome.Kind.CONCURRENT_USE);
            if (!told && r.outcomes().size() < 2) {
                silent.add(row);
            }
        }
        assertEquals(List.of(), silent);
    }

    /** With the check off, a use is a step instead: each is found in both orders. */
    @Test
    void aSearchFindsBothOrdersOfEachUseWithTheCheckOff() {
        List<String> one = new ArrayList<>();
        for (String row : SharedUses.names()) {
            SearchResult r = Scenario.of(SharedUses.class, "run", row)
                    .with(Option.CONCURRENT_USE, "**", Treatment.ConcurrentUse.EXPLORED)
                    .search()
                    .bound(1)
                    .run();
            if (r.outcomes().size() < 2) {
                one.add(row);
            }
        }
        assertEquals(List.of(), one);
    }
}
