package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.jdk.RightPrograms;
import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Everyday programs that are right ({@link RightPrograms}) have one outcome, in both editions: no deadlock, no step limit
 * from a wait of the JDK's taken for work, no unlocked use, no exception.
 *
 * <p>{@code -Dright.bound=2 -Dright.runs=1500} looks further.
 */
class RightProgramsTest {
    @Test
    @Tag("slow")
    void aRightProgramHasOneOutcome() {
        int bound = Integer.getInteger("right.bound", 1), runs = Integer.getInteger("right.runs", 200);
        List<String> wrong = new ArrayList<>();
        for (String name : RightPrograms.NAMES) {
            for (Edition edition : new Edition[] {Edition.E2026_12_TYPICAL, Edition.E2026_12_MAXIMAL}) {
                SearchResult r = Scenario.of(RightPrograms.class, "run", name)
                        .edition(edition)
                        .memoryModel(MemoryModel.SEQUENTIAL)
                        .search()
                        .bound(bound)
                        .maxRuns(runs)
                        .run();
                boolean finished = r.outcomes().values().stream().allMatch(o -> o.kind() == Outcome.Kind.FINISHED);
                if (r.outcomes().size() != 1 || !finished) {
                    wrong.add(name + " (" + edition + "): " + r.outcomes().keySet());
                }
            }
        }
        assertEquals(List.of(), wrong);
    }
}
