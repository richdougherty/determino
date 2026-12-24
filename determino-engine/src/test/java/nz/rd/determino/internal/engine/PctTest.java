package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/** PCT's variants: the timeslice, and {@link Oracle#pctClassic} over threads alone. */
class PctTest {
    private static Set<String> labels(Body p, int runs, java.util.function.LongFunction<Oracle> oracle) {
        Set<String> seen = new TreeSet<>();
        for (long seed = 0; seed < runs; seed++) {
            Outcome o = Engine.run(p, new Config(oracle.apply(seed)));
            seen.add(o.label());
            assertEquals(o.label(), Engine.run(p, new Config(Oracle.replay(o.schedule(), false))).label(), o.schedule().toString());
        }
        return seen;
    }

    @Test
    void aTimesliceEndsALongRun() {
        // Depth 1, no change points: strict priorities run each adder to the end, and no update is lost.
        assertEquals(Set.of("count=40"), labels(Programs.racyCounter(20), 20, s -> Oracle.pct(s, 1, 100)));
        assertEquals(Set.of("count=40"), labels(Programs.racyCounter(20), 20, s -> Oracle.pct(s, 1, 100, 0)));
        Set<String> sliced = labels(Programs.racyCounter(20), 20, s -> Oracle.pct(s, 1, 100, 3));
        assertTrue(sliced.stream().anyMatch(l -> !l.equals("count=40")), sliced.toString());
    }

    @Test
    void theSpinnersTurnDoesNotStarveAThread() {
        // A thread that only looks stands aside until something changes or the spinners have their turn. PCT gave the
        // turn a priority like any agent: above the writer's, the spinners and their turn took every step and the
        // writer never ran (a run to the step limit, no matter the timeslice, as the turn and the spinners alternate).
        // Depth 1: no change point to drop a spinner below the writer.
        for (int spinners = 1; spinners <= 2; spinners++) {
            for (long seed = 0; seed < 30; seed++) {
                for (int timeslice : new int[] {0, 50}) {
                    Outcome o = Engine.run(Programs.spinnersAndWriter(spinners),
                            new Config(Oracle.pct(seed, 1, 100, timeslice)).stepLimit(20_000));
                    assertEquals("done", o.label(), spinners + " spinner(s), seed " + seed + ", timeslice " + timeslice);
                }
            }
        }
    }

    @Test
    void noTimesliceIsPct() {
        for (long seed = 0; seed < 10; seed++) {
            Outcome a = Engine.run(Programs.racyCounter(10), new Config(Oracle.pct(seed, 3, 50)));
            Outcome b = Engine.run(Programs.racyCounter(10), new Config(Oracle.pct(seed, 3, 50, 0)));
            assertEquals(a.schedule(), b.schedule());
        }
    }

    @Test
    void classicOrdersThreadsAndLeavesStoreBuffersEager() {
        // PCT over agents delays a store by giving its buffer a low priority; over threads, a buffer drains at once.
        assertTrue(labels(Programs.storeBuffering(Toy::tso, false), 60, s -> Oracle.pct(s, 2, 50)).contains("0 0"));
        Set<String> classic = labels(Programs.storeBuffering(Toy::tso, false), 60, s -> Oracle.pctClassic(s, 2, 50));
        assertTrue(!classic.contains("0 0") && classic.size() > 1, classic.toString());
        Set<String> lost = labels(Programs.racyCounter(20), 40, s -> Oracle.pctClassic(s, 2, 60));
        assertTrue(lost.stream().anyMatch(l -> !l.equals("count=40")), lost.toString());
    }

    /**
     * Of two threads that change points dropped, the one dropped last may go first. It never did: each point put its thread
     * below everyone, so no run of depth 3 gave the second of these orders.
     */
    @Test
    void eitherOfTwoDroppedThreadsMayGoFirst() {
        Body program = main -> {
            StringBuilder log = new StringBuilder();
            java.util.List<Ctx> threads = new java.util.ArrayList<>();
            for (String name : new String[] {"a", "b", "c"}) {
                threads.add(main.spawn(name, t -> {
                    for (int i = 1; i <= 2; i++) {
                        t.step(Op.change("log", "log"));
                        log.append(name).append(i).append(' ');
                    }
                }));
            }
            for (Ctx t : threads) {
                Toy.join(main, t);
            }
            main.emit(log.toString().trim());
        };
        Set<String> seen = labels(program, 3_000, s -> Oracle.pct(s, 3, 15));
        assertTrue(seen.contains("a1 b1 c1 c2 a2 b2"), seen.toString());
        assertTrue(seen.contains("a1 b1 c1 c2 b2 a2"), seen.toString());
    }
}
