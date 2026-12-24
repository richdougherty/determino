package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.RandomUses;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import nz.rd.determino.internal.engine.SystemProperties;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * Random small programs whose threads use two lists with and without a lock ({@link RandomUses}): a search that leaves out
 * the runs that others show would be pruned finds what one that makes them all does, each race in each of its wordings, and
 * each run left out would have been pruned.
 *
 * <p>It fails too if no program reported a race, or none did under a weak model what it can't under SEQUENTIAL: it would
 * tell nothing then. A few programs from a fixed seed here, after a few of its own. To search further: {@code -Dtest=GeneratedUsesTest -Duses.count=2000 -Duses.seed=7
 * -Duses.models=SEQUENTIAL,JMM,ARM64 -Duses.bound=3 -Duses.runs=20000}, the last the most runs of a search: one that has more is
 * left out.
 */
class GeneratedUsesTest {
    /** Two that a weak model shows more of, which random ones rarely are: messages passed, and stores buffered; with a list in each. */
    private static final List<String> WEAK = List.of(" |PQs|qps", " |Pqs|Qps", " |PQa|qpa", " |Pqa|Qpa");

    @Test
    void aSearchThatForetellsRunsFindsWhatOneThatMakesThemDoes() {
        long seed = Long.getLong("uses.seed", 11);
        int count = Integer.getInteger("uses.count", 12), races = 0;
        Set<String> weak = new HashSet<>();
        String[] models = System.getProperty("uses.models", "SEQUENTIAL,JMM,ARM64").split(",");
        for (int i = 0; i < count; i++) {
            String program = i < WEAK.size() ? WEAK.get(i) : program(new Random(seed * 1_000_003 + i));
            for (int bound = 1; bound <= Integer.getInteger("uses.bound", 2); bound++) {
                for (String model : models) {
                    Scenario s = Scenario.of(RandomUses.class, "run", program)
                            .edition(Edition.E2026_12_MINIMAL)
                            .memoryModel(MemoryModel.valueOf(model));
                    SearchResult off = search(s, bound, "off");
                    if (!off.complete()) {
                        continue;
                    }
                    String which = "\"" + program + "\" under " + model + " at bound " + bound;
                    Set<String> found = off.outcomes().keySet();
                    assertEquals(found, search(s, bound, "on").outcomes().keySet(), which);
                    assertEquals(found, search(s, bound, "checked").outcomes().keySet(), which + ", checked");
                    if (!weak.contains(model) && !sequentialGives(s, bound, found)) {
                        weak.add(model);
                    }
                    races += found.stream().anyMatch(o -> o.startsWith("CONCURRENT_USE")) ? 1 : 0;
                }
            }
        }
        assertTrue(races > 0, "no search reported a race");
        for (String model : models) {
            assertTrue(model.equals("SEQUENTIAL") || weak.contains(model), model + " was as strong as SEQUENTIAL");
        }
    }

    /**
     * What the test's method returns is output, and comes before or after what a thread prints as it dies: a search finds
     * both. Main's return used to say nothing of the output it adds to, so a run that differed in that order alone was
     * left out.
     */
    @Test
    void aReturnedValueIsOrderedWithWhatADyingThreadPrints() {
        for (String model : List.of("SEQUENTIAL", "JMM", "ARM64")) {
            Scenario s = Scenario.of(RandomUses.class, "run", "d|x")
                    .edition(Edition.E2026_12_MINIMAL)
                    .memoryModel(MemoryModel.valueOf(model));
            Set<String> all = s.search().bound(1).reduction(Reduction.NONE).run().outcomes().keySet();
            assertEquals(3, all.size(), model + ": " + all); // Before, after, and main's end first, which ends the run.
            assertEquals(all, s.search().bound(1).run().outcomes().keySet(), model);
        }
    }

    /**
     * A search may name one of two misused lists, and the other only once the first is mended: a run ends at the first race
     * it meets, and what goes by the race isn't a step, so the run that would meet the other first is pruned. Accepted for
     * now, as a test of the program fails either way.
     */
    @Test
    void ofTwoMisusedListsASearchMayNameOne() {
        Scenario s = Scenario.of(RandomUses.class, "run", "|ab|ba")
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(MemoryModel.SEQUENTIAL);
        Set<String> all = s.search().bound(1).reduction(Reduction.NONE).run().outcomes().keySet();
        Set<String> some = s.search().bound(1).run().outcomes().keySet();
        assertTrue(all.stream().anyMatch(o -> o.contains("a java.util.ArrayList,")), all.toString());
        assertTrue(all.stream().anyMatch(o -> o.contains("a java.util.LinkedList,")), all.toString());
        assertEquals(1, some.size(), some.toString());
        assertTrue(some.iterator().next().startsWith("CONCURRENT_USE"), some.toString());
    }

    /** Whether SEQUENTIAL ends the program in each of {@code found}, races aside, given four more departures; or may, by a search cut short. */
    private static boolean sequentialGives(Scenario s, int bound, Set<String> found) {
        SearchResult r = search(s.memoryModel(MemoryModel.SEQUENTIAL), bound + 4, "on");
        return !r.complete()
                || found.stream().allMatch(o -> o.startsWith("CONCURRENT_USE") || r.outcomes().containsKey(o));
    }

    private static SearchResult search(Scenario s, int bound, String foresight) {
        String was = System.getProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT);
        System.setProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT, foresight);
        try {
            return s.search().bound(bound).maxRuns(Integer.getInteger("uses.runs", 400)).run();
        } catch (AssertionError e) {
            throw new AssertionError(s.describe() + " at bound " + bound + ": " + e.getMessage(), e);
        } finally {
            if (was == null) {
                System.clearProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT);
            } else {
                System.setProperty(SystemProperties.INTERNAL_SEARCH_FORESIGHT, was);
            }
        }
    }

    /** Two threads or three, besides main, which mostly only joins them. */
    private static String program(Random r) {
        return (r.nextInt(6) == 0 ? "d" : "") + (r.nextInt(3) == 0 ? part(r, 3) : "") + " |" + part(r, 4) + "|" + part(r, 4)
                + (r.nextInt(3) == 0 ? "|" + part(r, 3) : "");
    }

    private static String part(Random r, int most) {
        StringBuilder s = new StringBuilder();
        boolean locked = false;
        for (int n = 1 + r.nextInt(most); n > 0; n--) {
            if (r.nextInt(6) == 0) {
                s.append(locked ? ')' : '(');
                locked = !locked;
            }
            s.append(RandomUses.LETTERS.charAt(r.nextInt(RandomUses.LETTERS.length())));
            if (r.nextInt(4) == 0) {
                s.append(r.nextBoolean() ? 'a' : 'b');
            }
        }
        if (r.nextInt(12) == 0) {
            s.append('x');
        }
        return s.append(locked ? ")" : "").toString();
    }
}
