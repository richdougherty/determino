package nz.rd.determino.junit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.junit.Subjects.AsyncTasks;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import nz.rd.determino.Scenario;
import nz.rd.determino.Treatment;
import nz.rd.determino.internal.engine.OwnSteps;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What the few runs of a plain {@link DeterminoTest} find in tasks on the common pool, whose own steps are most of a run. */
@Tag("reproducer")
class FewRunsTest {
    private static Scenario scenario(String method) throws NoSuchMethodException {
        return DeterminoExtension.scenario(AsyncTasks.class.getDeclaredMethod(method), AsyncTasks.class);
    }

    @ParameterizedTest
    @CsvSource({
        "aCountLosesAnUpdate, expected: <2> but was: <1>",
        "checksThenActs, expected: <0> but was: <-1>",
        "locksInOppositeOrder, DEADLOCK",
        "sharesAList, CONCURRENT_USE"
    })
    void aPlainTestFindsARaceOfTwoAsyncTasks(String method, String says) throws Exception {
        for (long seed : new long[] {0, 1_000, 2_000}) {
            Scenario s = scenario(method);
            AssertionError e = assertThrows(AssertionError.class, () -> Determino.check(s, Determino.Runs.few().seed(seed)), "from seed " + seed);
            assertTrue(e.getMessage().contains(says), e.getMessage());
        }
    }

    /** The seed that a failure names makes the same run by itself: its kind doesn't go by how many went before. */
    @Test
    void aSeedNamedAgainMakesTheSameRun() throws Exception {
        Scenario s = scenario("aCountLosesAnUpdate");
        String few = assertThrows(AssertionError.class, () -> Determino.check(s, Determino.Runs.few())).getMessage();
        Matcher last = Pattern.compile("then random seeds? (?:\\d+ to )?(\\d+), and found").matcher(few);
        assertTrue(last.find(), few);
        String again = assertThrows(AssertionError.class, () -> Determino.check(s, Determino.Runs.usual().seeds(1).seed(Long.parseLong(last.group(1))))).getMessage();
        assertEquals(few.substring(few.indexOf("THREW")), again.substring(again.indexOf("THREW")));
    }

    /** Runs that switch only at the program's own steps miss a race inside the JDK's code; the others are there for it. */
    @Test
    void aRaceInsideTheJdksCodeIsFoundByTheOtherSeeds() {
        Scenario s = Scenario.of(AsyncTasks.class, "sharesAListSteppedInside").treat(Treatment.UNDER_TEST, "java.util.ArrayList");
        assertEquals(Set.of("size=3"), sizes(s, 1), "the odd seeds");
        assertTrue(sizes(s, 0).contains("size=2"), "the even seeds");
    }

    private static Set<String> sizes(Scenario s, int from) {
        Set<String> seen = new TreeSet<>();
        for (int seed = from; seed < 200; seed += 2) {
            Oracle o = Determino.random(seed);
            assertEquals(from == 1, o instanceof OwnSteps);
            Outcome made = s.run(o);
            if (made.kind() != Outcome.Kind.PRUNED) {
                seen.add(made.label());
            }
        }
        return seen;
    }
}
