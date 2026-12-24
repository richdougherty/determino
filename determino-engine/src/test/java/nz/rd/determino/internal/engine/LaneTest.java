package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CyclicBarrier;
import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Runs kept to one processor ({@link Lane}): Linux only, and off unless asked for. */
class LaneTest {
    private boolean before;

    @BeforeEach
    void pinned() {
        before = Lane.pin;
        assumeTrue(Affinity.available());
        Lane.pin = true;
    }

    @AfterEach
    void asBefore() {
        Lane.pin = before;
    }

    private static Set<Integer> allowed() {
        Object mask = Affinity.mask();
        assertTrue(Affinity.get(mask));
        Set<Integer> all = new TreeSet<>();
        for (int i = 0; i < Affinity.MOST; i++) {
            if (Affinity.has(mask, i)) {
                all.add(i);
            }
        }
        return all;
    }

    /** Two threads, and what each may run on; {@code inRun} runs on the first. */
    private static Body lookers(List<Set<Integer>> seen, Runnable inRun) {
        return main -> {
            seen.add(allowed());
            inRun.run();
            Toy.join(main, main.spawn("a", t -> seen.add(allowed())));
        };
    }

    @Test
    void aRunsThreadsShareOneProcessorAndTheCallerGetsItsOwnBack() {
        Set<Integer> callers = allowed();
        for (int i = 0; i < 50; i++) {
            List<Set<Integer>> seen = Collections.synchronizedList(new ArrayList<>());
            Outcome o = Engine.run(lookers(seen, () -> {}), new Config(Oracle.usual()));
            assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
            assertEquals(2, seen.size());
            assertEquals(1, seen.get(0).size(), seen.toString());
            assertEquals(seen.get(0), seen.get(1));
            assertTrue(callers.containsAll(seen.get(0)));
            assertEquals(callers, allowed());
        }
    }

    /** With the caller kept to some processors already (a container's, or taskset's), a run stays within them. */
    @Test
    void aRunStaysWithinTheProcessorsItsCallerMayUse() {
        Object own = Affinity.mask();
        assertTrue(Affinity.get(own));
        int last = Collections.max(allowed());
        assertTrue(Affinity.pin(last));
        try {
            List<Set<Integer>> seen = Collections.synchronizedList(new ArrayList<>());
            Engine.run(lookers(seen, () -> {}), new Config(Oracle.usual()));
            assertEquals(List.of(Set.of(last), Set.of(last)), seen);
            assertEquals(Set.of(last), allowed());
        } finally {
            Affinity.set(own);
        }
    }

    @Test
    void runsAtOnceKeepToProcessorsOfTheirOwn() throws Exception {
        assumeTrue(allowed().size() >= 2);
        CyclicBarrier both = new CyclicBarrier(2);
        List<List<Set<Integer>>> seen = List.of(new ArrayList<>(), new ArrayList<>());
        List<Thread> callers = new ArrayList<>();
        for (List<Set<Integer>> s : seen) {
            callers.add(new Thread(() -> Engine.run(
                    lookers(s, () -> {
                        try {
                            both.await();
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    }),
                    new Config(Oracle.usual()))));
        }
        callers.forEach(Thread::start);
        for (Thread t : callers) {
            t.join();
        }
        assertEquals(2, new java.util.HashSet<>(List.of(seen.get(0).get(0), seen.get(1).get(0))).size(), seen.toString());
    }

    @Test
    void aSearchFindsAndCountsTheSame() {
        SearchResult pinned = search();
        Lane.pin = false;
        SearchResult free = search();
        assertEquals(free.runs(), pinned.runs());
        assertEquals(free.pruned(), pinned.pruned());
        assertEquals(free.outcomes(), pinned.outcomes());
    }

    private static SearchResult search() {
        return Explorer.of(Programs.racyCounter(2)).bound(2).run();
    }
}
