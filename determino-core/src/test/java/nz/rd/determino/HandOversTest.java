package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.jdk.HandOvers;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** What the JDK's classes promise to order is never reported as a race, whichever of them run inside. */
class HandOversTest {
    @Test
    void aMapHandedOverIsNeverReported() {
        List<String> wrong = new ArrayList<>();
        for (Edition edition : new Edition[] {Edition.E2026_12_TYPICAL, Edition.E2026_12_MAXIMAL}) {
            for (String way : HandOvers.names()) {
                SearchResult r = Scenario.of(HandOvers.class, "run", way).edition(edition).search().bound(1).maxRuns(300).run();
                for (Outcome o : r.outcomes().values()) {
                    if (o.kind() != Outcome.Kind.FINISHED) {
                        wrong.add(edition + ", " + way + ": " + o.label());
                    }
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /** The program's code in a concurrent map's forEach meets what was put after the call began: before, that was a race. */
    @Test
    @Tag("reproducer")
    void aMapMetInAForEachIsNotReported() {
        for (String kind : List.of("ConcurrentHashMap", "ConcurrentSkipListMap")) {
            for (String how : HandOvers.through()) {
                Set<String> found = Scenario.of(HandOvers.class, "throughWhile", kind, how).search().bound(1).run().outcomes().keySet();
                assertEquals(Set.of("1", "2"), found, kind + " " + how);
            }
        }
    }
}
