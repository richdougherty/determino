package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import examples.promise.Scenarios;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * A Java translation of Scala 2.13's {@code DefaultPromise}. The faithful version is never reported as broken; each
 * planted bug is found, and replays from its schedule. Under the JMM's letter for the program's code.
 */
class PromiseTest {
    private static final int SEEDS = 60;

    private static final Map<String, String> CORRECT = Map.of(
            "callbacksRaceCompletion", "a=Success[value=42]x1 b=Success[value=42]x1 completed=true",
            "racingCompleters", "ok",
            "publication", "Success[value=hello]",
            "poolTasks", "f0=Success[value=0]x1 f1=Success[value=1]x1 f2=Success[value=4]x1 f3=Success[value=9]x1",
            "flatMapLinking", "inner=Success[value=7]x1 outer=Success[value=7]x1 outer=Success[value=7] inner=Success[value=7]",
            "flatMapLoop", "loop=Success[value=0]x1",
            "sharedInnerLinking", "inner=Success[value=7]x1 one=Success[value=7]x1 two=Success[value=7]x1"
                    + " values=Success[value=7]/Success[value=7]/Success[value=7]");

    private static Scenario scenario(String scenario, String bug) {
        return Scenario.of(Scenarios.class, scenario, bug).memoryModel(MemoryModel.JMM);
    }

    @Test
    void theFaithfulTranslationIsNeverReportedAsBroken() {
        CORRECT.forEach((scenario, expected) -> {
            Set<String> seen = new TreeSet<>();
            for (int seed = 0; seed < SEEDS; seed++) {
                seen.add(scenario(scenario, "NONE").run(Oracle.random(seed, 0.3)).label());
            }
            assertEquals(Set.of(expected), seen, scenario);
        });
    }

    @Test
    void lostCallbackWhenAddingWithoutCas() {
        String bad = findBug("callbacksRaceCompletion", "LOST_CALLBACK");
        assertTrue(bad.contains("completed=false") || !bad.contains("b=") || !bad.contains("a="), bad);
    }

    @Test
    void doubleDispatchWhenCallbacksAreSubmittedBeforeTheCas() {
        assertTrue(findBug("callbacksRaceCompletion", "DOUBLE_DISPATCH").contains("x2"));
        assertTrue(findBug("racingCompleters", "DOUBLE_DISPATCH").contains("x2"));
    }

    @Test
    void unsafeCacheIsCaughtByTheMemoryModel() {
        assertEquals("null", findBug("publication", "UNSAFE_CACHE"));
    }

    @Test
    void poolIfInsteadOfWhileIsAStolenWakeup() {
        assertTrue(findBug("poolTasks", "POOL_IF").contains("NullPointerException"));
    }

    @Test
    void linkingThatDropsCallbacks() {
        assertFalse(findBug("flatMapLinking", "LINK_DROPS_CALLBACKS").contains("inner=Success[value=7]x1"));
    }

    private static String findBug(String scenario, String bug) {
        Scenario s = scenario(scenario, bug);
        for (int seed = 0; seed < 200; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.3));
            if (!o.label().equals(CORRECT.get(scenario))) {
                assertEquals(o.label(), s.replay(o.schedule()).label(), "its schedule replays");
                return o.label();
            }
        }
        return fail(bug + " not found in " + scenario);
    }
}
