package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Test;

/**
 * Programs written to break {@link Reduction#NEEDED_DEPARTURES}, each of which lost an outcome under an
 * earlier version of it. Plain search and the reduced search must give
 * the same outcomes.
 */
class ReductionReviewTest {
    private static void same(String program, int bound) {
        assertEquals("", ToyText.compare(program, bound, false, false, Integer.MAX_VALUE, false), program + " at bound " + bound);
    }

    private static void same(Body program, int bound) {
        assertEquals(Explorer.of(program).bound(bound).reduction(Reduction.NONE).run().outcomes().keySet(),
                Explorer.of(program).bound(bound).reduction(Reduction.NEEDED_DEPARTURES).run().outcomes().keySet());
    }

    /** Two buffers left behind came out in the order they were left: a memory. Now by name. */
    @Test
    void storesLeftBehindKeepNoOrderOfTheirOwn() {
        same("tso; A: l S, w a 1, r g, ul S; B: l L, w b 1, ul L; C: l L, w g 1, f; D: l S, r a; y: aw a 1, r b", 3);
    }

    /** How long a turn of spinning takes depends on whether anything else could step, which a local step changes. */
    @Test
    void aTurnTakenAheadOfWorkRacesWithWhatItPasses() {
        same("sc; t0: sp v0 1, t; t1: w v1 1", 1);
        same("sc; t0: sp v0 1, t; t1: w v1 1", 2);
    }

    /** A step that ends the run doesn't commute with what the others would have done after it. */
    @Test
    void aStepThatEndsTheRunTouchesAnything() {
        same("sc; d: w x 1, e", 1);
        same("sc; A: r x, throw; B: w y 1, e", 1);
    }

    /** Which of two parents spawned first decided which child was the elder: a memory. Age is the place in the spawn tree. */
    @Test
    void aThreadsAgeIsNotWhenItWasSpawned() {
        Body program = main -> {
            Toy.Memory m = Toy.sc();
            Toy.Var p = new Toy.Var("p"), q = new Toy.Var("q"), v = new Toy.Var("v"), x = new Toy.Var("x"), y = new Toy.Var("y"),
                    d1 = new Toy.Var("d1"), d2 = new Toy.Var("d2");
            int[] r = new int[2];
            Ctx[] child = new Ctx[2];
            Ctx tp = main.spawn("P", c -> {
                m.write(c, p, 1, null);
                child[0] = c.spawn("c1", k -> {
                    k.await(Op.use("await", "v"), () -> v.value >= 1, Engine.NEVER);
                    r[0] = m.read(k, x, null);
                    m.write(k, d1, 1, null);
                    k.await(Op.use("await", "v"), () -> v.value == 2, Engine.NEVER);
                    r[1] = m.read(k, y, null);
                });
            });
            Ctx tq = main.spawn("Q", c -> {
                m.write(c, q, 1, null);
                child[1] = c.spawn("c2", k -> {
                    k.await(Op.use("await", "v"), () -> v.value >= 1, Engine.NEVER);
                    m.write(k, x, 2, null);
                    m.write(k, d2, 1, null);
                    k.await(Op.use("await", "v"), () -> v.value == 2, Engine.NEVER);
                    m.write(k, y, 2, null);
                });
            });
            Ctx tw = main.spawn("W", c -> {
                m.write(c, v, 1, null);
                c.await(Op.use("await", "d1"), () -> d1.value == 1, Engine.NEVER);
                c.await(Op.use("await", "d2"), () -> d2.value == 1, Engine.NEVER);
                m.write(c, v, 2, null);
            });
            Toy.join(main, tp);
            Toy.join(main, tq);
            Toy.join(main, tw);
            Toy.join(main, child[0]);
            Toy.join(main, child[1]);
            main.emit("c1 read x=" + r[0] + " y=" + r[1]);
        };
        same(program, 1);
        same(program, 2);
    }

    /** What a thread does with no step ({@link Engine.Spi#unseen}) can race with a step that was passed over: the run counts. */
    @Test
    void whatIsDoneUnseenRacesWithAStepPassedOver() {
        Body program = main -> {
            Op lock = Op.change("lock", "l");
            main.spawn("a", a -> {
                a.step(lock);
                a.emit("a");
            });
            main.spawn("b", b -> {
                b.step(Op.change("write", "mine of b"));
                b.engine().unseen(lock);
                b.emit("b");
            });
        };
        assertEquals(2, Explorer.of(program).bound(1).reduction(Reduction.NONE).run().outcomes().size());
        same(program, 1);
    }
}
