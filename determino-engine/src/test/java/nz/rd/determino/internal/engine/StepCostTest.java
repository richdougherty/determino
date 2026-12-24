package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/** What the engine does at each step of a run of many threads, counted: none of it may come to depend on more than it must. */
class StepCostTest {
    private static final int WAITING = 30, STEPS = 1_000;

    /**
     * {@link #WAITING} threads wait while the first takes {@link #STEPS} steps; {@code asked[1]} is how often
     * their guards were asked meanwhile.
     */
    private static Body waiting(long[] asked, int[] placings) {
        return t -> {
            boolean[] over = {false};
            List<Ctx> waiters = new ArrayList<>();
            for (int i = 0; i < WAITING; i++) {
                waiters.add(t.spawn(null, w -> w.await(
                        Op.use("wait for", "over"),
                        () -> {
                            asked[0]++;
                            return over[0];
                        },
                        Engine.NEVER)));
            }
            Ctx other = t.spawn(null, u -> {
                for (int i = 0; i < 10; i++) {
                    u.step(Op.use("read", "x"));
                }
            });
            for (Ctx w : waiters) { // Until each has come to its wait.
                t.await(Op.use("see", "over"), () -> t.blockedOn(w) != null, Engine.NEVER);
            }
            long before = asked[0];
            int placed = Engine.of(t).order.placings;
            for (int i = 0; i < STEPS; i++) {
                t.step(Op.use("read", "x"));
            }
            asked[1] = asked[0] - before;
            placings[0] = Engine.of(t).order.placings - placed;
            t.step(Op.change("end", "over"));
            over[0] = true;
        };
    }

    /** A waiting thread's guard was asked twice a step: whether it can step, and again for the blocked threads. */
    @Test
    void aWaitingThreadIsAskedOnceAStep() {
        for (Oracle oracle : new Oracle[] {Oracle.usual(), Oracle.random(1, 0), wrapped(Oracle.usual())}) {
            long[] asked = {0, 0};
            Outcome o = Engine.run(waiting(asked, new int[1]), new Config(oracle));
            assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
            assertTrue(asked[1] <= (STEPS + 1L) * WAITING, asked[1] + " times in " + STEPS + " steps");
        }
    }

    /** The threads were put in their places again at every step, though the same thread ran on. */
    @Test
    void aThreadThatRunsOnLeavesTheOrderAsItIs() {
        int[] placings = {0};
        Engine.run(waiting(new long[2], placings), new Config(Oracle.usual()));
        assertTrue(placings[0] <= 2, placings[0] + " times in " + STEPS + " steps");
    }

    /** Threads that had ended, and machine agents that never step again, were gone over at every later step. */
    @Test
    void whatHasEndedIsForgotten() {
        int[] left = {0};
        Outcome o = Engine.run(
                t -> {
                    for (int i = 0; i < 50; i++) {
                        Ctx child = t.spawn(null, c -> c.engine().add(new Once("once " + c.id())));
                        t.await(Op.use("join", "thread " + child.id()), () -> t.ended(child), Engine.NEVER);
                    }
                    t.step(Op.local("after"));
                    for (Engine.Agent a : Engine.of(t).order) {
                        left[0]++;
                    }
                    left[0] += Engine.of(t).unfinished.size() + Engine.of(t).order.machine.size();
                },
                new Config(Oracle.usual()));
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        // This thread, the clock and the spinners' turn; the thread; the two again.
        assertEquals(6, left[0]);
    }

    /**
     * Each time a thread stopped running and went back to its place, every agent was looked for among all the threads: a
     * run of thousands of threads that sleep or wait spent most of its time on that.
     */
    @Test
    void puttingAThreadBackDoesNotCompareEveryAgentWithEveryThread() {
        int[] compared = {0};
        Outcome o = Engine.run(
                t -> {
                    t.engine().add(new Compared(compared));
                    int[] turn = {0};
                    for (int i = 0; i < WAITING; i++) {
                        int mine = i;
                        t.spawn(null, w -> {
                            for (int round = 0; round < 10; round++) {
                                int at = round * WAITING + mine;
                                w.await(Op.use("wait for a turn", "turn"), () -> turn[0] == at, Engine.NEVER);
                                w.step(Op.change("pass it on", "turn"));
                                turn[0]++;
                            }
                        });
                    }
                },
                new Config(Oracle.usual()));
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        assertEquals(0, compared[0]);
    }

    /** A machine's agent with nothing to do, that counts how often it is compared with another. */
    private static final class Compared extends Engine.Internal {
        private final int[] compared;

        Compared(int[] compared) {
            super("compared", Engine.Rank.EAGER);
            this.compared = compared;
        }

        @Override
        public boolean equals(Object other) {
            compared[0]++;
            return this == other;
        }

        @Override
        public int hashCode() {
            return 1;
        }

        @Override
        protected Op pending() {
            return Op.local("nothing");
        }

        @Override
        protected boolean enabled() {
            return false;
        }

        @Override
        protected void step(Engine.Spi engine) {}
    }

    private static final class Once extends Engine.Internal {
        private boolean done;

        Once(String id) {
            super(id, Engine.Rank.EAGER);
        }

        @Override
        protected Op pending() {
            return Op.change("arrive", id);
        }

        @Override
        protected boolean enabled() {
            return !done;
        }

        @Override
        protected boolean over() {
            return done;
        }

        @Override
        protected void step(Engine.Spi engine) {
            done = true;
        }
    }

    /**
     * A choice's views are made when they are looked at: they must show the choice as it was, however late that is. Threads
     * that stand aside, wait on what they last looked at, and end are all among them.
     */
    @Test
    void aChoiceKeptShowsWhatItShowedThen() {
        Function<Function<Choice.Next, Object>, List<Object>> run = keep -> {
            List<Object> kept = new ArrayList<>();
            Engine.run(
                    t -> {
                        int[] x = {0};
                        t.spawn("spinner", s -> {
                            while (x[0] == 0) {
                                s.pause(Op.use("look at", "x"));
                            }
                        });
                        t.spawn("waiter", w -> w.await(
                                () -> Op.use("wait at " + x[0], "x"), () -> x[0] == 3, Engine.NEVER));
                        for (int i = 0; i < 3; i++) {
                            t.step(Op.change("write", "x"));
                            x[0]++;
                        }
                    },
                    new Config(new Oracle() {
                        private final Oracle random = Oracle.random(3, 0.4);

                        @Override
                        public int next(Choice.Next c) {
                            kept.add(keep.apply(c));
                            return random.next(c);
                        }

                        @Override
                        public int resolve(Choice.Resolve c) {
                            return 0;
                        }
                    }));
            return kept;
        };
        List<Object> then = run.apply(Choice.Next::toString);
        List<String> later = run.apply(c -> c).stream().map(Object::toString).toList();
        assertTrue(then.size() > 5, then.toString());
        assertTrue(then.toString().contains("spinning"), then.toString());
        assertEquals(then, later);
    }

    /** An oracle of the caller's, which the engine can't know not to look at the blocked threads. */
    private static Oracle wrapped(Oracle oracle) {
        return new Oracle() {
            @Override
            public int next(Choice.Next c) {
                assertTrue(c.blocked().size() <= WAITING + 1);
                return oracle.next(c);
            }

            @Override
            public int resolve(Choice.Resolve c) {
                return oracle.resolve(c);
            }
        };
    }
}
