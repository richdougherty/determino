package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The end of the last thread that isn't a daemon ends the run, whatever the daemons were about to do: so which thread
 * ends last matters to a search that leaves runs out, even of threads that share nothing else.
 */
@Tag("reproducer")
class EndOfRunSearchTest {
    /**
     * {@code D}, a daemon, waits for {@code B} to end and prints. {@code A} has nothing to do with either, but while it is
     * there {@code D} gets to print, though {@code B} has ended. Was: a search by either reduction said it was complete
     * without that outcome, as what {@code A}'s end does was settled when {@code A} got there, not when it took the step.
     */
    @Test
    void aDaemonGetsAsFarAsTheOthersEndsLetIt() {
        Body program = main -> {
            Ctx[] b = new Ctx[1];
            main.spawn("A", a -> a.step(Op.change("write", "a")));
            b[0] = main.spawn("B", c -> c.step(Op.change("write", "b")));
            main.spawn(
                    "D",
                    d -> {
                        Toy.join(d, b[0]);
                        d.step(Op.change("print", "stdout"));
                        d.emit("D saw B end");
                    },
                    true);
        };
        for (int bound : new int[] {1, 2, 3}) {
            same(program, bound, Reduction.NEEDED_DEPARTURES, "bound " + bound);
        }
        same(program, Integer.MAX_VALUE, Reduction.SLEEP_SETS, "no bound");
        assertEquals(2, Explorer.of(program).bound(2).run().outcomes().size());
    }

    /** Small random programs whose threads nobody joins at the end, a third of them daemons, which wait for each other and throw. */
    @Test
    void searchesOfProgramsWithDaemonsLoseNothing() {
        for (int seed = 0; seed < 150; seed++) {
            same(program(seed), 2, Reduction.NEEDED_DEPARTURES, "seed " + seed);
        }
    }

    private static void same(Body program, int bound, Reduction reduction, String which) {
        SearchResult all = Explorer.of(program).bound(bound).reduction(Reduction.NONE).run();
        SearchResult some = Explorer.of(program).bound(bound).reduction(reduction).run();
        assertTrue(all.complete() && some.complete(), which);
        assertEquals(all.outcomes().keySet(), some.outcomes().keySet(), which);
    }

    private static Body program(int seed) {
        SplittableRandom r = new SplittableRandom(seed);
        int threads = 3;
        boolean[] daemon = new boolean[threads];
        List<int[]> steps = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            daemon[t] = r.nextInt(3) == 0;
            steps.add(new int[] {r.nextInt(4), r.nextInt(threads), r.nextInt(5), r.nextInt(threads)});
        }
        return main -> {
            Toy.Memory m = Toy.sc();
            Toy.Var[] v = {new Toy.Var("x"), new Toy.Var("y"), new Toy.Var("z")};
            Ctx[] started = new Ctx[threads];
            for (int t = 0; t < threads; t++) {
                int me = t;
                started[t] = main.spawn(
                        "t" + t,
                        c -> {
                            int[] mine = steps.get(me);
                            for (int i = 0; i < mine.length; i += 2) {
                                int which = mine[i + 1];
                                switch (mine[i]) {
                                    case 0 -> print(c, "read " + m.read(c, v[which], null));
                                    case 1 -> m.write(c, v[which], 1, null);
                                    case 2 -> {
                                        if (which != me) {
                                            c.await(
                                                    Op.use("join", "thread t." + which),
                                                    () -> started[which] != null && c.ended(started[which]),
                                                    Engine.NEVER);
                                            print(c, "joined " + which);
                                        }
                                    }
                                    case 3 -> print(c, "here");
                                    default -> throw new IllegalStateException("thrown by " + me);
                                }
                            }
                        },
                        daemon[t]);
            }
        };
    }

    private static void print(Ctx c, String what) {
        c.step(Op.change("print", "stdout"));
        c.emit(c.name() + " " + what);
    }
}
