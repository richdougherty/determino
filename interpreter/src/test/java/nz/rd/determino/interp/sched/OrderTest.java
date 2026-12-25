package nz.rd.determino.interp.sched;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/** Searches on a world of a few lines, with no machine: two threads that each read a counter and write one more. */
class OrderTest {
    /** One run: "ab" is a's step, then b's, and so on, with what the counter came to. */
    private static String run(Chooser by, List<Trace.Choice> chose) {
        int[] did = {0, 0}, read = {0, 0};
        int counter = 0;
        StringBuilder steps = new StringBuilder();
        while (did[0] + did[1] < 4) {
            int who = did[0] == 2 ? 1 : 0;
            if (did[0] < 2 && did[1] < 2) {
                who = by.choose("step", 2);
                chose.add(new Trace.Choice("step", 2, who));
            }
            if (did[who]++ == 0) {
                read[who] = counter;
            } else {
                counter = read[who] + 1;
            }
            steps.append("ab".charAt(who));
        }
        return steps + " " + counter;
    }

    private static List<String> runs(Order order, int bound) {
        List<String> all = new ArrayList<>();
        for (Chooser by = order.next(); by != null && all.size() < bound; by = order.next()) {
            List<Trace.Choice> chose = new ArrayList<>();
            all.add(run(by, chose));
            order.ended(chose);
        }
        return all;
    }

    @Test
    void depthFirstHasEveryOrderOnce() {
        assertEquals(List.of("aabb 2", "abab 1", "abba 1", "baab 1", "baba 1", "bbaa 2"), runs(new DepthFirst(), 100));
    }

    @Test
    void depthFirstCanStartOver() {
        DepthFirst order = new DepthFirst();
        runs(order, 3);
        order.startOver();
        assertEquals(6, runs(order, 100).size());
    }

    @Test
    void aRandomWalkIsTheSameForTheSameSeedAndNeverEnds() {
        List<String> once = runs(new RandomWalk(7), 100);
        assertEquals(once, runs(new RandomWalk(7), 100));
        assertEquals(100, once.size());
        assertEquals(6, new TreeSet<>(once).size());
        assertTrue(!once.equals(runs(new RandomWalk(8), 100)) && !new RandomWalk(7).canHaveAll());
    }

    /** Every second run is a random one, and the others are depth first's, all of them, in its order. */
    @Test
    void inTurnsHasDepthFirstsRunsAndRandomOnesBetween() {
        List<String> mixed = runs(new InTurns(7), 100), deep = new ArrayList<>(), random = new ArrayList<>();
        for (int i = 0; i < mixed.size(); i++) {
            (i % 2 == 0 ? deep : random).add(mixed.get(i));
        }
        assertEquals(runs(new DepthFirst(), 100), deep);
        assertEquals(runs(new RandomWalk(7), random.size()), random);
    }
}
