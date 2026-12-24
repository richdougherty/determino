package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.jdk.SharedEffects;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeSet;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * Random small programs of calls into the JDK ({@link SharedEffects}), each searched with and without leaving out the runs
 * that a search takes to show nothing new: an outcome only the whole search finds is an effect that no step tells of, or
 * tells wrongly.
 *
 * <p>A few programs from a fixed seed here. To search further: {@code -Dtest=GeneratedEffectsTest -Deffects.count=600
 * -Deffects.seed=7}; {@code -Deffects.bound=2} for two departures, {@code -Deffects.program=tname|tname} for one program.
 *
 * <p>With the search told of no effect that isn't a step ({@code RunSpi.unseen} emptied), 3 of 200 programs show it.
 */
class GeneratedEffectsTest {
    /** A program whose search takes more runs than this is passed over. */
    private static final int RUNS = 1_000;

    @Test
    void whatASearchLeavesOutShowsNothingNew() {
        long seed = Long.getLong("effects.seed", 1);
        int count = Integer.getInteger("effects.count", 20), bound = Integer.getInteger("effects.bound", 1);
        String one = System.getProperty("effects.program");
        List<String> wrong = new ArrayList<>();
        int compared = 0;
        for (int i = 0; i < (one == null ? count : 1); i++) {
            SplittableRandom r = new SplittableRandom(seed * 1_000_003 + i);
            String program = one == null ? program(r) : one;
            Edition edition = r.nextInt(4) == 0 ? Edition.E2026_12_MAXIMAL : Edition.E2026_12_TYPICAL;
            SearchResult some = search(program, edition, bound, Reduction.NEEDED_DEPARTURES, RUNS);
            SearchResult all = search(program, edition, bound, Reduction.NONE, 5 * RUNS);
            if (some.runs() >= RUNS || all.runs() >= 5 * RUNS) {
                continue;
            }
            compared++;
            Set<String> missed = new TreeSet<>(all.outcomes().keySet()), more = new TreeSet<>(some.outcomes().keySet());
            missed.removeAll(some.outcomes().keySet());
            more.removeAll(all.outcomes().keySet());
            if (!missed.isEmpty() || !more.isEmpty()) {
                wrong.add(program + " (" + edition + "): " + some.runs() + " runs of " + all.runs() + " missed " + missed
                        + " and made up " + more);
            }
        }
        System.out.println("GeneratedEffectsTest: seed " + seed + ", bound " + bound + ": " + compared + " programs compared, "
                + wrong.size() + " wrong");
        assertEquals(List.of(), wrong, "seed " + seed);
    }

    private static SearchResult search(String program, Edition edition, int bound, Reduction reduction, int runs) {
        // Under a memory model each call outside is a fence, which orders two of them that aren't told to conflict.
        return Scenario.of(SharedEffects.class, "run", program)
                .edition(edition)
                .memoryModel(MemoryModel.SEQUENTIAL)
                .explore(bound, reduction, runs);
    }

    /**
     * Two or three threads that make up to three calls each, of a few: so that two threads often make the same one. Mostly
     * of the calls that touch what they say, as around one that may touch anything next to nothing is left out.
     */
    private static String program(SplittableRandom r) {
        List<String> from = new ArrayList<>(SharedEffects.TOLD);
        if (r.nextInt(6) == 0) {
            from.addAll(SharedEffects.ANYTHING);
        }
        String first = from.get(r.nextInt(from.size()));
        List<String> calls = new ArrayList<>(List.of(first));
        for (int more = r.nextInt(4); more > 0; more--) {
            calls.add(r.nextInt(3) == 0 ? like(first, from, r) : from.get(r.nextInt(from.size())));
        }
        int threads = r.nextInt(3) == 0 ? 3 : 2;
        StringBuilder program = new StringBuilder();
        for (int t = 0; t < threads; t++) {
            program.append(t == 0 ? "" : "|");
            int n = 1 + r.nextInt(threads == 3 ? 2 : 3);
            for (int i = 0; i < n; i++) {
                program.append(i == 0 ? "" : ",").append(calls.get(r.nextInt(calls.size())));
            }
        }
        return program.toString();
    }

    /** A call on the same thing as {@code call}: those are named alike. */
    private static String like(String call, List<String> from, SplittableRandom r) {
        String stem = call.replaceAll("[^a-z].*", "");
        List<String> alike = from.stream().filter(c -> c.startsWith(stem)).toList();
        return alike.get(r.nextInt(alike.size()));
    }
}
