package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;
import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.internal.engine.toy.Toy.Var;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/** Runs a search leaves out as earlier ones show that they would be pruned ({@link Siblings}): it is right about them. */
class ForesightTest {
    /** The search with foresight, checked, gives what the one without does, but for the pruned runs not made. */
    private static SearchResult same(Body program, int bound, UnaryOperator<Config> configure) {
        SearchResult off = search(program, bound, configure, Explorer.Foresight.OFF, 1);
        SearchResult checked = search(program, bound, configure, Explorer.Foresight.CHECKED, 1);
        SearchResult on = search(program, bound, configure, Explorer.Foresight.ON, 1);
        assertEquals(told(off), told(on));
        assertEquals(off.runs() - off.pruned(), on.runs() - on.pruned());
        assertEquals(off.stepLimited(), on.stepLimited());
        assertEquals(off.mostSteps(), on.mostSteps());
        assertEquals(off.spinsSkipped(), on.spinsSkipped());
        assertEquals(on.runs(), checked.runs());
        assertEquals(told(on), told(checked));
        return on;
    }

    private static SearchResult search(
            Body program, int bound, UnaryOperator<Config> configure, Explorer.Foresight foresight, int threads) {
        return Explorer.of(program)
                .bound(bound)
                .configure(configure)
                .foresight(foresight)
                .finishes(false) // Some of these programs print with no step, so runs that are alike may print in another order.
                .threads(threads)
                .run();
    }

    /** The outcomes in the order found, each with its schedule and what raced in it. */
    private static String told(SearchResult r) {
        StringBuilder sb = new StringBuilder();
        r.schedules().forEach((label, schedule) ->
                sb.append(label).append(" by ").append(schedule).append(" ").append(r.races().get(label)).append('\n'));
        return sb.toString();
    }

    private static final UnaryOperator<Config> PLAIN = c -> c;
    /** How many longer programs {@link #anObjectNamedByWhoFirstUsedItIsTheSameUnderAnotherName} tries: {@code -Dforesight.named}. */
    private static final int NAMED = Integer.getInteger("foresight.named", 60);

    /** {@link ForesightCampaign} over a few programs of each shape: locks, buffers, the clock, spinning. */
    @Test
    void aRunForetoldToBePrunedWouldBe() {
        List<ReductionCampaign.Shape> shapes = new ArrayList<>();
        for (String mode : new String[] {"default", "agents", "machine", "spin"}) {
            shapes.addAll(List.of(ReductionCampaign.shapes(mode)));
        }
        for (ReductionCampaign.Shape s : shapes) {
            for (int seed = 0; seed < 8; seed++) {
                boolean busy = s.time() && seed % 2 == 1;
                assertNull(ForesightCampaign.wrong(s, seed, 1 + seed / 6, busy, new AtomicLong()));
            }
        }
    }

    /**
     * Programs whose threads nobody joins, some of them daemons, some of whose stores are still in their buffers at the
     * end: which thread ends last decides what the run leaves undone, and no op says so.
     */
    @Test
    void theEndOfTheRunIsForetoldToo() {
        for (int seed = 0; seed < 150; seed++) {
            same(unjoined(seed), 1 + seed % 2, PLAIN);
        }
    }

    /**
     * {@code c}, let go before {@code u}'s first step, ran to its end, and {@code u} stepped with nothing having raced. Let
     * go before {@code u}'s next, by when {@code a} has ended, it does the same: {@code u} keeps the run going, so whether
     * {@code c} ends before {@code a} or after doesn't matter. If {@code u} is a daemon it may.
     */
    @Test
    void endsDontMatterWhileTheThreadPassedOverKeepsTheRunGoing() {
        SearchResult kept = same(endsBefore(false), 1, PLAIN), daemon = same(endsBefore(true), 1, PLAIN);
        assertEquals(10, kept.runs()); // 11 where ends always matter.
        assertEquals(16, daemon.runs());
    }

    private static Body endsBefore(boolean daemon) {
        return main -> {
            boolean[] done = new boolean[2];
            main.spawn(
                    "u",
                    u -> {
                        u.step(Op.change("write", "u1"));
                        u.await(Op.use("wait for", "a"), () -> done[0], Engine.NEVER);
                        for (int i = 2; i < 6; i++) {
                            u.step(Op.change("write", "u" + i));
                        }
                    },
                    daemon);
            main.spawn("a", a -> {
                a.step(Op.change("done", "a"));
                done[0] = true;
            });
            main.spawn("c", c -> c.step(Op.change("write", "c")));
        };
    }

    static Body unjoined(int seed) {
        return main -> {
            SplittableRandom r = new SplittableRandom(seed);
            Toy.Memory m = r.nextBoolean() ? Toy.tso() : Toy.sc();
            Var[] v = {new Var("x"), new Var("y")};
            List<Body> bodies = new ArrayList<>();
            boolean[] daemon = new boolean[4];
            for (int t = 0; t < 4; t++) {
                int n = 1 + r.nextInt(3);
                int[] kinds = new int[n], vars = new int[n];
                for (int i = 0; i < n; i++) {
                    kinds[i] = r.nextInt(5);
                    vars[i] = r.nextInt(2);
                }
                daemon[t] = r.nextBoolean();
                bodies.add(c -> {
                    for (int i = 0; i < n; i++) {
                        Var x = v[vars[i]];
                        switch (kinds[i]) {
                            case 0 -> c.emit(c.name() + " read " + m.read(c, x, null));
                            case 1 -> c.step(Op.local("local"));
                            case 2 -> c.await(Op.use("await", x.toString()), () -> x.value != 0, Engine.NEVER);
                            default -> m.write(c, x, 1, null);
                        }
                    }
                });
            }
            for (int t = 0; t < 3; t++) {
                main.spawn("t" + t, bodies.get(t), daemon[t]);
            }
            bodies.get(3).run(main);
        };
    }

    /**
     * The second thread, let go early, comes to wait for {@code x} to be 2, which only the first thread can see to: the
     * first thread's step was taken with no choice, and what waited then was missed.
     */
    @Test
    void aWaitMetWhereNobodyElseCouldStepIsARace() {
        same(
                t -> {
                    int[] x = {0};
                    Ctx writer = t.spawn("writer", w -> {
                        for (int i = 1; i <= 2; i++) {
                            w.step(Op.change("write", "x"));
                            x[0] = i;
                        }
                    });
                    Ctx waiter = t.spawn("waiter", w -> {
                        w.step(Op.change("write", "y"));
                        w.await(Op.use("await", "x"), () -> x[0] == 2, Engine.NEVER);
                    });
                    Toy.join(t, writer);
                    Toy.join(t, waiter);
                },
                1,
                PLAIN);
    }

    /**
     * A thread that takes its buffer's step in its place, at a fence: that it was about to is part of what the earlier
     * leaf showed. Past the fence it goes on to read with a store still in its buffer, and that races.
     */
    @Test
    void aStepTakenByAnotherHandIsForetoldOnlyWhileThatHandWouldTakeIt() {
        same(
                t -> {
                    Toy.Memory m = Toy.tso();
                    Var x = new Var("x"), y = new Var("y"), z = new Var("z");
                    Ctx one = t.spawn("one", c -> {
                        m.write(c, x, 1, null);
                        m.fence(c);
                        m.write(c, y, 1, null);
                        c.emit("one saw z = " + m.read(c, z, null));
                    });
                    Ctx two = t.spawn("two", c -> {
                        m.write(c, z, 1, null);
                        m.fence(c);
                        c.emit("two saw y = " + m.read(c, y, null));
                    });
                    Toy.join(t, one);
                    Toy.join(t, two);
                },
                1,
                PLAIN);
    }

    /** A leaf that would come to the step limit before the step passed over isn't pruned: it stalls. */
    @Test
    void aRunThatWouldStallFirstIsMade() {
        Body program = t -> {
            t.spawn("other", o -> {
                for (int i = 0; i < 10; i++) {
                    o.step(Op.change("write", "y"));
                }
            });
            while (true) {
                t.step(Op.change("write", "x"));
            }
        };
        SearchResult r = same(program, 1, c -> c.stepLimit(100));
        assertTrue(r.stepLimited() > 1, r.toString());
    }

    /** Where another thread's steps race with nothing, one run shows it for a long stretch of places to depart at. */
    @Test
    void aLongRunIsNotGoneOverForEachOfItsSteps() {
        int steps = 3_000;
        Body program = t -> {
            Ctx other = t.spawn("other", o -> {
                for (int i = 0; i < steps; i++) {
                    o.step(Op.change("write", "y" + i % 7));
                }
            });
            for (int i = 0; i < steps; i++) {
                t.step(Op.change("write", "x" + i % 5));
            }
            Toy.join(t, other);
        };
        SearchResult r = search(program, 1, PLAIN, Explorer.Foresight.ON, 1);
        assertTrue(r.complete());
        assertTrue(r.runs() < 20, r.runs() + " runs");
    }

    /**
     * An agent passed over, and passed over again, isn't let step while nothing has raced with it: the run would be
     * pruned as it did, at any depth. With two departures of three, that is most of what the reduction prunes here.
     */
    @Test
    void anAgentPassedOverIsNotTriedUntilSomethingRacesWithItsStep() {
        Body program = main -> {
            for (String t : new String[] {"a", "b", "c"}) {
                Var own = new Var(t);
                main.spawn(t, c -> {
                    for (int i = 0; i < 3; i++) {
                        c.step(Op.change("write", own));
                    }
                });
            }
        };
        SearchResult r = same(program, 3, PLAIN);
        assertTrue(r.runs() <= 200, r.runs() + " runs"); // 332 if they are made.
    }

    /**
     * Objects are named by who first used them ({@code Cell@t.0#1}), so one that nobody had used before two runs parted has
     * another name in each: what one run did to it was not seen to race with what the other did.
     */
    @Test
    void anObjectNamedByWhoFirstUsedItIsTheSameUnderAnotherName() {
        int foretold = 0;
        for (int seed = 0; seed < 300; seed++) {
            Body program = namedByFirstUse(seed);
            int bound = 1 + seed % 2;
            int made = same(program, bound, PLAIN).runs();
            foretold += search(program, bound, PLAIN, Explorer.Foresight.OFF, 1).runs() - made;
        }
        assertTrue(foretold > 1_000, foretold + " foretold");
        for (int seed = 0; seed < NAMED; seed++) {
            same(namedByFirstUse(seed, 5), 1 + seed % 2, PLAIN);
        }
    }

    /** An object named before two runs parted isn't another by another name: each thread's work on its own was gone over step by step. */
    @Test
    void workOnAnObjectOfItsOwnIsForetold() {
        Body program = main -> {
            for (int t = 0; t < 2; t++) {
                main.spawn("t" + t, c -> {
                    for (int i = 0; i < 50; i++) {
                        c.step(Op.change("write", "Cell@" + c.id() + "#1.x"));
                    }
                });
            }
        };
        SearchResult r = same(program, 1, PLAIN);
        assertTrue(r.runs() < 10, r.runs() + " runs"); // 54 when it is gone over.
    }

    private static Body namedByFirstUse(int seed) {
        return namedByFirstUse(seed, 3);
    }

    /** Threads that each make {@code accesses} accesses to three cells. */
    static Body namedByFirstUse(int seed, int accesses) {
        return main -> {
            SplittableRandom r = new SplittableRandom(seed);
            int[] value = new int[3];
            String[] names = new String[3];
            java.util.Map<String, Integer> named = new java.util.HashMap<>();
            for (int t = 0; t < 3; t++) {
                int[] cells = r.ints(accesses, 0, 3).toArray();
                boolean[] writes = new boolean[accesses];
                for (int i = 0; i < accesses; i++) {
                    writes[i] = r.nextBoolean();
                }
                main.spawn("t" + t, c -> {
                    for (int i = 0; i < cells.length; i++) {
                        int cell = cells[i];
                        if (names[cell] == null) {
                            names[cell] = "Cell@" + c.id() + "#" + named.merge(c.id(), 1, Integer::sum);
                        }
                        String location = names[cell] + ".x";
                        if (writes[i]) {
                            c.step(Op.change("write", location));
                            value[cell]++;
                        } else {
                            c.step(Op.use("read", location));
                            c.emit(c.name() + " read " + value[cell]);
                        }
                    }
                });
            }
        };
    }

    /**
     * A lock that is free is taken with no step, and one that is held is waited for: only the layer above knows that an
     * earlier run used it ({@link Engine.Spi#unseen}).
     */
    @Test
    void aLockTakenUnseenCounts() {
        int foretold = 0;
        for (int seed = 0; seed < 300; seed++) {
            foretold += foretold(sharing(seed, true), 1 + seed % 2);
        }
        assertTrue(foretold > 500, foretold + " foretold");
    }

    /**
     * Of a step after which a thread touches very many things, only that is kept ({@link Recorded.Did}): anything races
     * with it. So a run that passes it over goes on, and must not be foretold to be pruned, as what is known exactly says.
     */
    @Test
    void aStepThatTouchedTooMuchToListIsForetoldByWhatIsKeptOfIt() {
        same(
                main -> {
                    main.spawn("busy", c -> {
                        for (int i = 0; i < 5; i++) {
                            c.step(Op.change("write", "mine " + i));
                            for (int touched = 0; i == 3 && touched < 100; touched++) {
                                c.engine().unseen(Op.change("set", "element " + touched));
                            }
                        }
                    });
                    main.spawn("other", c -> {
                        c.step(Op.change("write", "other's"));
                        c.step(Op.change("write", "other's"));
                    });
                },
                1,
                PLAIN);
    }

    /** Threads that share what neither a step nor the layer above tells of: it says that much, and nothing is foretold by a leaf. */
    @Test
    void whatThreadsShareUnseenKeepsRunsFromBeingForetold() {
        for (int seed = 0; seed < 300; seed++) {
            foretold(sharing(seed, false), 1 + seed % 2);
        }
    }

    private static int foretold(Body program, int bound) {
        int made = same(program, bound, PLAIN).runs();
        return search(program, bound, PLAIN, Explorer.Foresight.OFF, 1).runs() - made;
    }

    /**
     * Threads that hold one of two locks around a step now and then, some by a step and some by none if the lock is
     * free; it {@code tells} of each of those, or only that it doesn't.
     */
    private static Body sharing(int seed, boolean tells) {
        return main -> {
            if (!tells) {
                main.engine().sharesUnseen();
            }
            SplittableRandom r = new SplittableRandom(seed);
            Ctx[] owner = new Ctx[2];
            for (int t = 0; t < 3; t++) {
                int[] locks = {r.nextInt(3), r.nextInt(3), r.nextInt(3)}; // 2: none.
                boolean[] steps = {r.nextBoolean(), r.nextBoolean(), r.nextBoolean()};
                main.spawn("t" + t, c -> {
                    for (int i = 0; i < locks.length; i++) {
                        int lock = locks[i];
                        boolean step = steps[i];
                        Op take = Op.change("lock", "lock " + lock);
                        if (lock < 2) {
                            if (step || owner[lock] != null) {
                                c.await(take, () -> owner[lock] == null, Engine.NEVER);
                            }
                            owner[lock] = c;
                            c.emit(c.name() + " has " + lock);
                            if (tells) {
                                c.engine().unseen(take);
                            }
                        }
                        c.step(Op.change("write", "mine of " + c.id()));
                        if (lock < 2) {
                            if (step) {
                                c.step(Op.change("unlock", "lock " + lock));
                            }
                            owner[lock] = null;
                            if (tells) {
                                c.engine().unseen(take);
                            }
                        }
                    }
                });
            }
        };
    }

    /** What the workers of a parallel search guess, and in what order they end, doesn't change what is counted. */
    @Test
    void aParallelSearchCountsTheSame() {
        ReductionCampaign.Shape[] shapes = ReductionCampaign.shapes("default");
        for (int seed = 0; seed < 24; seed++) {
            ReductionCampaign.Shape s = shapes[seed % shapes.length];
            Body program = ReductionCampaign.program(ReductionCampaign.code(seed, s), s);
            SearchResult one = search(program, 2, PLAIN, Explorer.Foresight.ON, 1);
            for (Explorer.Foresight foresight : new Explorer.Foresight[] {Explorer.Foresight.ON, Explorer.Foresight.CHECKED}) {
                SearchResult four = search(program, 2, PLAIN, foresight, 4);
                assertEquals(told(one), told(four));
                assertEquals(one.runs(), four.runs());
                assertEquals(one.pruned(), four.pruned());
            }
        }
    }
}
