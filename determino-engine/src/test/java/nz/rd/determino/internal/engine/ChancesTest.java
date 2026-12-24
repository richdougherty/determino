package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.LongFunction;
import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Test;

/**
 * The chances that the random searches promise, counted over many seeds of programs small enough that every schedule can
 * be listed. The seeds are fixed, so a count is the same each time.
 */
class ChancesTest {
    /**
     * Every outcome of the program, by making each choice in each way: no bound, no reduction, and none of the
     * engine's own searching.
     */
    private static Set<String> everyOutcome(Body program) {
        Set<String> outcomes = new HashSet<>();
        int[] prefix = {};
        while (true) {
            List<int[]> made = new ArrayList<>(); // What was chosen, and of how many.
            int[] chosen = prefix;
            Oracle next = new Oracle() {
                private int choose(int size) {
                    int c = made.size() < chosen.length ? chosen[made.size()] : 0;
                    made.add(new int[] {c, size});
                    return c;
                }

                @Override
                public int next(Choice.Next c) {
                    return choose(c.size());
                }

                @Override
                public int resolve(Choice.Resolve c) {
                    return choose(c.size());
                }
            };
            outcomes.add(label(program, next));
            int last = made.size() - 1;
            while (last >= 0 && made.get(last)[0] == made.get(last)[1] - 1) {
                last--;
            }
            if (last < 0) {
                return outcomes;
            }
            prefix = made.subList(0, last + 1).stream().mapToInt(c -> c[0]).toArray();
            prefix[last]++;
        }
    }

    private static String label(Body program, Oracle oracle) {
        return Engine.run(program, new Config(oracle)).label();
    }

    private static Map<String, Integer> count(Body program, int seeds, LongFunction<Oracle> oracle) {
        Map<String, Integer> counts = new TreeMap<>();
        for (long seed = 0; seed < seeds; seed++) {
            counts.merge(label(program, oracle.apply(seed)), 1, Integer::sum);
        }
        return counts;
    }

    private static Oracle walk(long seed) {
        return Oracle.random(seed, 0.5);
    }

    private static LongFunction<Oracle> surw(Body program) {
        Oracle.Profile profile = Oracle.Profile.of(o -> Engine.run(program, new Config(o)));
        return seed -> Oracle.surw(seed, profile);
    }

    /**
     * Threads a, b, .. of a step for each character: at an x a thread adds its name to a log they share, and a dot is a
     * step of its own. The log is the outcome, so an outcome is an order of the x's.
     */
    private static Body log(String... threads) {
        return main -> {
            StringBuilder log = new StringBuilder();
            List<Ctx> started = new ArrayList<>();
            for (int i = 0; i < threads.length; i++) {
                String steps = threads[i];
                String name = name(i);
                started.add(main.spawn(name, t -> {
                    for (char step : steps.toCharArray()) {
                        if (step == 'x') {
                            t.step(Op.change("log", "log"));
                            log.append(name);
                        } else {
                            t.step(Op.change("work", "the work of " + name));
                        }
                    }
                }));
            }
            for (Ctx t : started) {
                Toy.join(main, t);
            }
            main.emit(log.toString());
        };
    }

    private static String name(int thread) {
        return "" + (char) ('a' + thread);
    }

    // ---- every outcome has a chance ----

    @Test
    void eachRandomSearchReachesEveryOutcome() {
        for (Body program : List.of(
                Programs.racyCounter(2),
                Programs.storeBuffering(Toy::tso, false),
                Programs.random(5, 2, 2, 2, Toy::sc), // With a lock.
                log("xx", "xx"))) {
            Set<String> every = everyOutcome(program);
            assertTrue(every.size() > 2, every.toString());
            assertEquals(every, count(program, 1_500, ChancesTest::walk).keySet(), "random walk");
            assertEquals(every, count(program, 1_500, Oracle::pos).keySet(), "POS");
            assertEquals(every, count(program, 1_500, surw(program)).keySet(), "SURW");
            // PCT is given the depth. No one depth is best for all outcomes, so the seeds take turns at 1 to 5.
            assertEquals(every, count(program, 3_000, s -> Oracle.pct(s, 1 + (int) (s % 5), 14)).keySet(), "PCT");
        }
    }

    // ---- PCT ----

    /**
     * Burckhardt et al.'s bound: of n threads that take k steps in all, a run at depth d finds a bug of depth d with
     * probability at least 1/(n k^(d-1)). Here the bug is how the log begins, and the
     * order takes the running thread away before its end d - 1 times. It isn't found at depth d - 1, so it is no
     * shallower.
     */
    @Test
    void pctFindsABugOfItsDepthAtLeastAsOftenAsItsBound() {
        for (String work : new String[] {"", "."}) { // With work between, more change points will do.
            String one = work + "x" + work;
            String two = work + "x" + work + "x" + work;
            pctFinds("ba", 1, 1_000, log(one, one));
            pctFinds("c", 1, 1_000, log(one, one, one));
            pctFinds("aba", 2, 3_000, log(two, one));
            pctFinds("bab", 2, 3_000, log(one, two));
            pctFinds("abab", 3, 12_000, log(two, two));
        }
    }

    private static void pctFinds(String order, int depth, int seeds, Body program) {
        Set<String> agents = new HashSet<>();
        long[] steps = {0};
        Engine.run(program, new Config(Oracle.usual()).listening(new Engine.Listener() {
            @Override
            public void onStep(Choice.View agent) {
                agents.add(agent.id());
                steps[0]++;
            }
        }));
        double bound = 1 / (agents.size() * Math.pow(steps[0], depth - 1));
        for (boolean classic : depth < 3 ? new boolean[] {false, true} : new boolean[] {false}) {
            String what = (classic ? "pctClassic" : "pct") + ", " + order + ", depth " + depth;
            int found = beginning(order, count(program, seeds, s -> pct(classic, s, depth, steps[0])));
            assertTrue(found >= bound * seeds, what + ": " + found + " of " + seeds + ", at least " + bound * seeds);
            if (depth > 1) {
                int shallower = beginning(order, count(program, 1_000, s -> pct(classic, s, depth - 1, steps[0])));
                assertEquals(0, shallower, what + ", found at depth " + (depth - 1));
            }
        }
    }

    private static int beginning(String order, Map<String, Integer> counts) {
        return counts.entrySet().stream()
                .filter(e -> e.getKey().startsWith(order))
                .mapToInt(Map.Entry::getValue)
                .sum();
    }

    private static Oracle pct(boolean classic, long seed, int depth, long steps) {
        return classic ? Oracle.pctClassic(seed, depth, steps) : Oracle.pct(seed, depth, steps);
    }

    // ---- POS ----

    /**
     * Thread b's second step races with each of a's in turn, and at each race that it hasn't lost yet it goes next half the
     * time: both draw afresh once a step they conflict with is taken. Had b kept its first priority it would go less and
     * less often, as a's steps so far would all have beaten it. Counted from {@code ba}, when both have begun: a thread's
     * beginning conflicts with nothing, so a low priority there keeps it from every race for as long as others can step.
     */
    @Test
    void posReversesARaceHalfTheTimeWhereverItFalls() {
        Map<String, Integer> counts = count(log("xxxxx", "xx"), 8_000, Oracle::pos);
        int left = beginning("ba", counts);
        for (String order : List.of("bab", "baab", "baaab", "baaaab")) {
            int next = beginning(order, counts);
            assertEquals(0.5, next / (double) left, 0.1, order + " in " + counts);
            left -= next;
        }
    }

    // ---- SURW ----

    /**
     * Each order of the interesting steps is equally likely. A thread's end is one of them, since the join races with it,
     * so an order of the log is as likely as there are places for the ends in it: {@code aabb} 4 in 20 and {@code abab} 3,
     * where a and b add two each. Work of a thread's own changes nothing. (The paper has the interesting steps
     * be one variable's, picked by the run; {@link Oracle.Profile} takes every target that was raced on.)
     */
    @Test
    void surwGivesEachOrderOfTheInterestingStepsTheSameChance() {
        for (String[] threads :
                new String[][] {{"xx", "xx"}, {"x....x", "xx"}, {"xxx", "xx"}, {"xx", "x", "x"}}) {
            Body program = log(threads);
            assertEquals("", unlike(expected(threads), count(program, 6_000, surw(program))), Arrays.toString(threads));
        }
    }

    /** The same measure tells a plain random walk, and POS, from an equal chance. */
    @Test
    void theOtherSearchesDoNot() {
        String[] threads = {"x....x", "xx"};
        for (LongFunction<Oracle> other : List.<LongFunction<Oracle>>of(ChancesTest::walk, Oracle::pos)) {
            assertFalse(unlike(expected(threads), count(log(threads), 6_000, other)).isEmpty());
        }
    }

    /** The orders whose share of the runs is more than a fifth off the expected one; empty for none. */
    private static String unlike(Map<String, Integer> expected, Map<String, Integer> counts) {
        double all = expected.values().stream().mapToInt(Integer::intValue).sum();
        int runs = counts.values().stream().mapToInt(Integer::intValue).sum();
        assertTrue(expected.keySet().containsAll(counts.keySet()), counts + " beyond " + expected);
        StringBuilder off = new StringBuilder();
        expected.forEach((order, ways) -> {
            double share = counts.getOrDefault(order, 0) / (ways / all * runs);
            if (share < 0.8 || share > 1.2) {
                off.append(order).append(" is ").append(share).append(" of its share; ");
            }
        });
        return off.toString();
    }

    /** For each order of the log, in how many ways the threads' ends can go into it. */
    private static Map<String, Integer> expected(String... threads) {
        int[] left = Arrays.stream(threads)
                .mapToInt(t -> t.replace(".", "").length() + 1) // And its end.
                .toArray();
        Map<String, Integer> ways = new TreeMap<>();
        interleave(left, "", ways);
        return ways;
    }

    private static void interleave(int[] left, String log, Map<String, Integer> ways) {
        boolean done = true;
        for (int t = 0; t < left.length; t++) {
            if (left[t] > 0) {
                done = false;
                left[t]--;
                interleave(left, left[t] == 0 ? log : log + name(t), ways);
                left[t]++;
            }
        }
        if (done) {
            ways.merge(log, 1, Integer::sum);
        }
    }
}
