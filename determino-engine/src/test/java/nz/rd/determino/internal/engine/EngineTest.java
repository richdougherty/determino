package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/** The engine on toy programs: schedules, replay, fairness, time, holds and the search. {@link Experiments} prints more. */
class EngineTest {
    private static final long MS = 1_000_000;

    private static Outcome usual(Body p) {
        return Engine.run(p, new Config(Oracle.usual()));
    }

    @Test
    void aRunReplaysFromItsDeparturesAndShrinksToTheOnesThatMatter() {
        Body counter = Programs.racyCounter(3);
        assertEquals("count=6", usual(counter).label());
        Outcome lost = null;
        for (int seed = 0; lost == null; seed++) {
            Outcome o = Engine.run(counter, new Config(Oracle.random(seed, 0.3)));
            lost = o.label().equals("count=6") ? null : o;
        }
        assertEquals(lost.label(), Engine.run(counter, new Config(Oracle.replay(lost.schedule(), false))).label());
        Shrinker.Result shrunk = Shrinker.shrink(counter, lost.schedule(), o -> !o.label().equals("count=6"));
        assertTrue(shrunk.schedule().departures().size() <= 2, shrunk.schedule().toString());

        // Under a config of the caller's: every replay is made under it.
        int[] configured = {0};
        Shrinker.Result again = Shrinker.shrink(counter, lost.schedule(), o -> !o.label().equals("count=6"), c -> {
            configured[0]++;
            return c.stepLimit(10_000);
        });
        assertEquals(again.runs(), configured[0]);
        assertEquals(shrunk.schedule(), again.schedule());
    }

    /** A million-step loop departs often, in a few ways: one text a departure filled gigabytes (DoubleAdderTest.testAddAndSumMT). */
    @Test
    void departuresThatSayTheSameShareTheText() {
        Outcome o = Engine.run(Programs.racyCounter(500), new Config(Oracle.random(1, 0.3)));
        java.util.Set<String> texts = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Schedule.Departure d : o.schedule().departures()) {
            texts.add(d.description());
        }
        assertTrue(o.schedule().departures().size() > 200, o.schedule().departures().size() + " departures");
        assertTrue(texts.size() < 30, texts.size() + " texts for " + o.schedule().departures().size() + " departures");
    }

    @Test
    void aStoreBufferIsAnAgent() {
        // Usually it steps at once, so the usual run is sequentially consistent; leaving a store in it is a departure.
        assertFalse(Explorer.of(Programs.storeBuffering(Toy::sc, false)).bound(3).reduction(Reduction.NONE).run().outcomes().containsKey("0 0"));
        assertTrue(Explorer.of(Programs.storeBuffering(Toy::tso, false)).bound(2).reduction(Reduction.NONE).run().outcomes().containsKey("0 0"));
        assertFalse(Explorer.of(Programs.storeBuffering(Toy::tso, true)).bound(4).reduction(Reduction.NONE).run().outcomes().containsKey("0 0"));
    }

    @Test
    void aSearchThatNeedsExactlyMaxRunsIsComplete() {
        Body p = Programs.storeBuffering(Toy::sc, false);
        int all = Explorer.of(p).bound(2).reduction(Reduction.NONE).run().runs();
        assertTrue(Explorer.of(p).bound(2).reduction(Reduction.NONE).maxRuns(all).run().complete());
        assertFalse(Explorer.of(p).bound(2).reduction(Reduction.NONE).maxRuns(all - 1).run().complete());
    }

    @Test
    void theClockIsAnAgent() {
        // Usually time passes only when nothing else can happen.
        assertEquals("leased", usual(Programs.leaseTimeout(10 * MS, 50 * MS)).label());
        assertEquals("timed out", usual(Programs.leaseTimeout(50 * MS, 10 * MS)).label());
        // A timeout that the usual run doesn't reach is a few departures away: the clock goes before a thread.
        // (With time that may pass while threads are busy: by default it passes only when nothing can step.)
        assertEquals(Set.of("leased", "timed out"), Explorer.of(Programs.leaseTimeout(10 * MS, 12 * MS)).bound(3).reduction(Reduction.NONE).configure(c -> c.busyTime(true)).run().outcomes().keySet());
        // Fairness, not a choice: time passes in the end for a thread that spins waiting for a sleeper (if time may pass
        // while it spins: this spinner has no hint).
        Outcome spin = Engine.run(Programs.spinForSleeper(5 * MS), new Config(Oracle.usual()).busyTime(true));
        assertEquals(Outcome.Kind.FINISHED, spin.kind());
    }

    @Test
    void holdingAThreadNeedsNothingFromTheEngine() {
        Experiments.Hold hold = new Experiments.Hold("holder", "Pool.release:before");
        // Holding a thread lets time pass only if time may pass while a thread could run.
        Outcome o = Engine.run(Programs.leaseTimeout(10 * MS, 50 * MS), new Config(hold).listening(hold).busyTime(true));
        assertEquals("timed out", o.label(), hold.log.toString());
    }

    @Test
    void reductionFindsTheSameOutcomesInFewerRuns() {
        long plainRuns = 0, reducedRuns = 0;
        for (int seed = 0; seed < 6; seed++) {
            Body p = Programs.random(seed, 2, 2, 2, Toy::sc);
            SearchResult plain = Explorer.of(p).bound(Integer.MAX_VALUE).reduction(Reduction.NONE).run();
            SearchResult reduced = Explorer.of(p).bound(Integer.MAX_VALUE).reduction(Reduction.SLEEP_SETS).run();
            assertEquals(plain.outcomes().keySet(), reduced.outcomes().keySet(), "seed " + seed);
            plainRuns += plain.runs();
            reducedRuns += reduced.runs();
        }
        assertTrue(reducedRuns * 5 < plainRuns, plainRuns + " plain, " + reducedRuns + " reduced");
        Body tso = Programs.storeBuffering(Toy::tso, false); // Buffers are agents like any other to the reduction.
        SearchResult plain = Explorer.of(tso).bound(Integer.MAX_VALUE).reduction(Reduction.NONE).run();
        SearchResult reduced = Explorer.of(tso).bound(Integer.MAX_VALUE).reduction(Reduction.SLEEP_SETS).run();
        assertEquals(plain.outcomes().keySet(), reduced.outcomes().keySet());
        assertTrue(reduced.runs() * 5 < plain.runs(), plain.runs() + " plain, " + reduced.runs() + " reduced");
    }

    @Test
    void underABoundOnlyDeparturesThatSomethingRacedWithAreNeeded() {
        // The same outcomes as the plain search within the same bound, exactly, in fewer runs.
        long plainRuns = 0, neededRuns = 0;
        for (int seed = 0; seed < 8; seed++) {
            for (Programs.MemoryMaker m : new Programs.MemoryMaker[] {Toy::sc, Toy::tso}) {
                Body p = Programs.random(seed, 3, 2, 2, m);
                SearchResult plain = Explorer.of(p).bound(2).reduction(Reduction.NONE).run();
                SearchResult needed = Explorer.of(p).bound(2).reduction(Reduction.NEEDED_DEPARTURES).run();
                assertEquals(plain.outcomes().keySet(), needed.outcomes().keySet(), "seed " + seed);
                plainRuns += plain.runs();
                neededRuns += needed.runs();
            }
        }
        assertTrue(neededRuns * 3 < plainRuns * 2, plainRuns + " plain, " + neededRuns + " needed");
    }

    @Test
    void theReductionNeedsAUsualOrderWithNoMemory() {
        // Found by ReductionCampaign. t0 waits for v1 == 2; t3 writes it. With the threads ordered by who ran most
        // recently, t3 going before t1 has begun lets t0 (blocked, but more recent than t1) go on before t1 for
        // nothing; had t1 begun first, as the reduction supposes it might as well, t1 would be ahead of t0.
        ReductionCampaign.Shape shape = new ReductionCampaign.Shape(4, 2, 2, 2, false, false);
        Body p = ReductionCampaign.program(ReductionCampaign.code(34, shape), shape);
        SearchResult plain = Explorer.of(p).bound(1).reduction(Reduction.NONE).oldestFirst(false).run();
        SearchResult needed = Explorer.of(p).bound(1).reduction(Reduction.NEEDED_DEPARTURES).oldestFirst(false).finishes(false).run();
        assertTrue(plain.outcomes().containsKey("1 1 | 0 0 0 0") && !needed.outcomes().containsKey("1 1 | 0 0 0 0"), "most recent first: " + needed.outcomes().keySet());
        assertEquals(Explorer.of(p).bound(1).reduction(Reduction.NONE).run().outcomes().keySet(), Explorer.of(p).bound(1).reduction(Reduction.NEEDED_DEPARTURES).run().outcomes().keySet());
    }

    @Test
    void aThreadWaitingForAStepRacesWithIt() {
        // t1 goes before t0's unlock, writes, and blocks on the lock: so t0 goes on (unlock, write) before t1 reads,
        // at one departure. Nothing t1 *did* conflicts with the unlock; its waiting does.
        var code = java.util.List.of(
                java.util.List.of(new ReductionCampaign.Insn(3, 0, 0), new ReductionCampaign.Insn(4, 0, 0), new ReductionCampaign.Insn(1, 0, 1)),
                java.util.List.of(new ReductionCampaign.Insn(1, 0, 2), new ReductionCampaign.Insn(3, 0, 0), new ReductionCampaign.Insn(0, 0, 0)));
        Body p = ReductionCampaign.program(code, new ReductionCampaign.Shape(2, 3, 1, 1, false, false));
        SearchResult plain = Explorer.of(p).bound(1).reduction(Reduction.NONE).run();
        assertTrue(plain.outcomes().containsKey("1 | 0 1"), plain.outcomes().keySet().toString());
        assertEquals(plain.outcomes().keySet(), Explorer.of(p).bound(1).reduction(Reduction.NEEDED_DEPARTURES).run().outcomes().keySet());
    }

    @Test
    void aRunThatEndsWithThreadsParkedEndsAtOnce() {
        for (int i = 0; i < 50; i++) {
            usual(Programs.parkedAtEnd(4));
        }
        long t0 = System.nanoTime();
        for (int i = 0; i < 200; i++) {
            assertEquals("main done", usual(Programs.parkedAtEnd(4)).output().get(0));
        }
        assertTrue((System.nanoTime() - t0) / 200 < 10 * MS, "teardown waits for something");
    }

    @Test
    void anOpMayTouchSeveralThings() {
        Op timedLock = Op.change("lock", "l").using(Op.TIME);
        assertTrue(timedLock.conflicts(Op.change("tick", Op.TIME)));
        assertTrue(timedLock.conflicts(Op.change("unlock", "l")));
        assertFalse(timedLock.conflicts(Op.use("read the time", Op.TIME)));
        assertFalse(timedLock.conflicts(Op.change("write", "x")));
        Op looking = Op.useAll("wait until", java.util.List.of("a.f", "b.g"));
        assertTrue(looking.conflicts(Op.change("write", "b.g")));
        assertFalse(looking.conflicts(Op.use("read", "b.g")));
        assertFalse(looking.conflicts(Op.change("write", "c.h")));
        assertTrue(looking.conflicts(Op.change("call", Op.ANYTHING)));
        assertTrue(Op.useAll("wait until", java.util.List.of()).isLocal());
        assertEquals("lock l", timedLock.toString());
    }

    /** A reader waiting for a flag in a loop with no hint: {@code while (flag == 0) {}}. */
    private static Body flagLoop(java.util.function.Supplier<Toy.Memory> memory) {
        return main -> {
            Toy.Memory m = memory.get();
            Toy.Var data = new Toy.Var("data"), ready = new Toy.Var("ready");
            Ctx writer = main.spawn("writer", t -> {
                m.write(t, data, 42, null);
                m.write(t, ready, 1, null);
                m.fence(t);
            });
            while (m.read(main, ready, null) == 0) {
                main.loop("the loop");
            }
            main.emit(String.valueOf(m.read(main, data, null)));
            Toy.join(main, writer);
        };
    }

    @Test
    void aLoopThatOnlyLooksIsWaitingAndCanBeSearched() {
        // A search has no fairness. Without the back-edge the reader, which is the running thread, runs for ever in
        // the usual run and every run is a million steps. With it, the loop's second look at the same thing is a
        // pause: the reader stands aside until the flag is written or the spinners have a turn.
        for (java.util.function.Supplier<Toy.Memory> memory : java.util.List.<java.util.function.Supplier<Toy.Memory>>of(Toy::sc, Toy::tso)) {
            SearchResult plain = Explorer.of(flagLoop(memory)).bound(2).reduction(Reduction.NONE).maxRuns(5_000).run();
            SearchResult reduced = Explorer.of(flagLoop(memory)).bound(2).reduction(Reduction.NEEDED_DEPARTURES).maxRuns(5_000).run();
            assertTrue(plain.complete() && plain.runs() < 500, plain.runs() + " runs");
            assertEquals(Set.of("42"), plain.outcomes().keySet());
            assertEquals(plain.outcomes().keySet(), reduced.outcomes().keySet());
            // No fewer here: with one thread beside the spinner, a turn taken ahead of it would be an idle turn if
            // taken after, and takes longer, so each such departure is kept.
            assertTrue(reduced.runs() <= plain.runs(), reduced.runs() + " of " + plain.runs());
        }
        Outcome usual = usual(flagLoop(Toy::sc));
        assertEquals("42", usual.label());
        assertTrue(usual.steps() < 30, usual.steps() + " steps");
    }

    @Test
    void aSpinnerAloneSpinsOnAndTimePassesForIt() {
        // Nobody will ever write the flag: the turn agent lets the spinner go round, a little longer each time, so a
        // spin for a moment far off is thousands of steps and a spin for nothing reaches the time limit.
        Body deadline = main -> {
            Toy.Memory m = Toy.sc();
            Toy.Var flag = new Toy.Var("flag");
            long until = 200 * MS;
            int spins = 0;
            while (m.read(main, flag, null) == 0 && main.now() < until) {
                main.step(Op.use("read the time", Op.TIME));
                main.loop("the loop");
                spins++;
            }
            main.emit("gave up after " + main.now() / MS + " ms");
        };
        Outcome o = usual(deadline);
        assertEquals("gave up after 200 ms", o.label());
        // The first thousand turns take a microsecond each (Engine.STEADY_SPINS), as a JDK spin before a park would.
        assertTrue(o.steps() < 10_000, o.steps() + " steps");
        Body forever = main -> {
            Toy.Memory m = Toy.sc();
            Toy.Var flag = new Toy.Var("flag");
            while (m.read(main, flag, null) == 0) {
                main.loop("the loop");
            }
        };
        assertEquals(Outcome.Kind.TIME_LIMIT, Engine.run(forever, new Config(Oracle.usual()).timeLimit(1_000 * MS)).kind());
    }

    @Test
    void aThreadThatBlocksIsNoLongerTheRunningThread() {
        // Found by the campaign with spin loops; the same holds for a sleeper and a tick. Three threads spin for a
        // value and a fourth writes it. If the last of them to pause were still "the running thread" when a turn
        // lets them all go on, it would go ahead of its elders for having run last: a memory in the usual order,
        // and the reduced search lost an outcome by it.
        ReductionCampaign.Shape shape = new ReductionCampaign.Shape("loops, four threads", 4, 2, 1, 0, false,
                ReductionCampaign.LOOP, ReductionCampaign.SPIN, ReductionCampaign.WRITE, ReductionCampaign.INCREMENT);
        for (int seed : new int[] {196, 3, 77}) {
            Body p = ReductionCampaign.program(ReductionCampaign.code(seed, shape), shape);
            for (int bound = 1; bound <= 2; bound++) {
                assertEquals(Explorer.of(p).bound(bound).reduction(Reduction.NONE).run().outcomes().keySet(),
                        Explorer.of(p).bound(bound).reduction(Reduction.NEEDED_DEPARTURES).run().outcomes().keySet(), "seed " + seed + " bound " + bound);
            }
        }
    }

    @Test
    void aStoreLeftInItsBufferCostsNoMoreForBeingMadeEarlier() {
        // Found by trying to prove the reduction for store buffers, then written by hand. u's store of z has to stay
        // in its buffer until p has read z, and p reads g first, which y writes once x lets it. With a passed-over
        // buffer next in line before the other threads (as it was), every hand-over from one thread to the next
        // while the store waits is a departure, so "u stores first, then x and y take their turns" costs two more
        // than "x and y first": the departure that put x and y first was needed, though nothing they do conflicts
        // with the store, and the reduced search dropped it and with it the outcome, at bound 3. A passed-over
        // buffer now waits behind every thread, and a store costs the same however early it is made.
        Body program = main -> {
            Toy.Memory m = Toy.tso();
            Toy.Var v = new Toy.Var("v"), z = new Toy.Var("z"), q = new Toy.Var("q"), g = new Toy.Var("g");
            int[] r = new int[3];
            java.util.List<Ctx> threads = java.util.List.of(
                    main.spawn("y", c -> {
                        c.await(Op.use("await", "v"), () -> v.value == 1, Engine.NEVER);
                        m.write(c, g, 1, null);
                        m.fence(c);
                    }),
                    main.spawn("u", c -> {
                        m.write(c, z, 1, null);
                        r[1] = m.read(c, q, null);
                        m.fence(c);
                    }),
                    main.spawn("x", c -> {
                        m.write(c, v, 1, null);
                        m.fence(c);
                    }),
                    main.spawn("p", c -> {
                        r[0] = m.read(c, g, null);
                        m.write(c, q, 1, null);
                        r[2] = m.read(c, z, null);
                        m.fence(c);
                    }));
            for (Ctx t : threads) {
                Toy.join(main, t);
            }
            main.emit("g=" + r[0] + " u read q=" + r[1] + " p read z=" + r[2]);
        };
        for (int bound = 1; bound <= 3; bound++) {
            SearchResult plain = Explorer.of(program).bound(bound).reduction(Reduction.NONE).run();
            SearchResult reduced = Explorer.of(program).bound(bound).reduction(Reduction.NEEDED_DEPARTURES).run();
            assertEquals(plain.outcomes().keySet(), reduced.outcomes().keySet(), "bound " + bound);
            assertTrue(reduced.runs() < plain.runs());
        }
        // Each store is left behind once, and that is all it costs.
        assertTrue(Explorer.of(program).bound(2).reduction(Reduction.NEEDED_DEPARTURES).run().outcomes().containsKey("g=1 u read q=0 p read z=0"));
    }

    @Test
    void aStoreAndItsBuffersStepDoNotCommute() {
        // Found by the campaign (spinning, buffers and the clock; seed 37, bound 2). A second store that joins a
        // buffer already left behind is left behind with it, for nothing; had the first store reached memory, the
        // second would arrive fresh and cost a departure to leave. So a store by the buffer's thread races with the
        // buffer's step, whatever the two variables are: both change the buffer, and say so.
        ReductionCampaign.Shape shape = new ReductionCampaign.Shape("spinning, buffers and the clock", 3, 3, 2, 1, true,
                ReductionCampaign.LOOP, ReductionCampaign.SPIN, ReductionCampaign.SLEEP, ReductionCampaign.TIME, ReductionCampaign.TIMED_LOCK,
                ReductionCampaign.UNLOCK, ReductionCampaign.WRITE, ReductionCampaign.INCREMENT, ReductionCampaign.AWAIT);
        Body p = ReductionCampaign.program(ReductionCampaign.code(37, shape), shape);
        assertEquals(Explorer.of(p).bound(2).reduction(Reduction.NONE).run().outcomes().keySet(),
                Explorer.of(p).bound(2).reduction(Reduction.NEEDED_DEPARTURES).run().outcomes().keySet());
        assertFalse(Op.change("store", "x").changing(new Op.Unsaid("buffer of t")).toString().contains("buffer"));
    }

    @Test
    void aSearchSaysWhatRacedWithEachStepADepartureMadeWait() {
        // Why a departure was needed is what a reader wants to know about it, and the reduction has worked it out.
        SearchResult r = Explorer.of(Programs.racyCounter(1)).bound(2).reduction(Reduction.NEEDED_DEPARTURES).run();
        String lost = r.outcomes().keySet().stream().filter(o -> !o.equals("count=2")).findFirst().orElseThrow();
        java.util.List<String> why = r.races().get(lost);
        assertFalse(why.isEmpty(), r.races().toString());
        assertTrue(why.stream().allMatch(w -> w.contains(" went before ") && w.contains("count")), why.toString());
        assertTrue(why.stream().anyMatch(w -> w.contains("raced with")), why.toString());
    }
}
