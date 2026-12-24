package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** A search keeps each outcome it found, not only its label: its kind, and what it threw. */
@Tag("reproducer")
class SearchOutcomesTest {
    @Test
    void aSearchKeepsEachOutcomeItFound() {
        SearchResult r = Explorer.of(ctx -> {
            int[] x = {0};
            Ctx other = ctx.spawn("other", c -> {
                c.step(Op.change("write", "x"));
                x[0] = 1;
            });
            ctx.step(Op.use("read", "x"));
            if (x[0] == 1) {
                throw new IllegalStateException("saw it");
            }
            ctx.await(Op.use("join", "other"), () -> ctx.ended(other), Engine.NEVER);
        }).bound(2).reduction(Reduction.NEEDED_DEPARTURES).run();
        assertEquals(r.schedules().keySet(), r.outcomes().keySet());
        boolean threw = false;
        for (Map.Entry<String, Outcome> e : r.outcomes().entrySet()) {
            assertEquals(e.getKey(), e.getValue().label());
            assertEquals(r.schedules().get(e.getKey()), e.getValue().schedule());
            threw |= e.getValue().kind() == Outcome.Kind.THREW && e.getValue().thrown().getMessage().equals("saw it");
        }
        assertTrue(threw, r.outcomes().toString());
        assertFalse(r.clean());
        // The result is a value: its maps can't be edited, as they once could.
        org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class, () -> r.outcomes().clear());
        org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class, () -> r.schedules().clear());
    }

    /**
     * A program that doesn't run the same way twice (here: a second thread only in the first run): a later run
     * that can't follow its prefix is DIVERGED, not a program exception thrown by the search's oracle.
     */
    @Test
    void aRunThatCannotFollowItsPrefixDiverges() {
        java.util.concurrent.atomic.AtomicInteger runs = new java.util.concurrent.atomic.AtomicInteger();
        SearchResult r = Explorer.of(ctx -> {
            boolean first = runs.getAndIncrement() == 0;
            Ctx a = ctx.spawn("a", c -> c.step(Op.change("write", "x")));
            Ctx b = first ? ctx.spawn("b", c -> c.step(Op.change("write", "x"))) : null;
            ctx.step(Op.use("read", "x"));
            ctx.await(Op.use("join", "a"), () -> ctx.ended(a), Engine.NEVER);
            if (b != null) {
                ctx.await(Op.use("join", "b"), () -> ctx.ended(b), Engine.NEVER);
            }
        }).bound(2).reduction(Reduction.NONE).run();
        boolean diverged = false;
        for (Outcome o : r.outcomes().values()) {
            assertTrue(o.kind() != Outcome.Kind.THREW, o.label());
            diverged |= o.kind() == Outcome.Kind.DIVERGED;
        }
        assertTrue(diverged, r.outcomes().keySet().toString());
    }

    @Test
    void aSearchWhoseRunsAllFinishIsClean() {
        SearchResult r = Explorer.of(Programs.racyCounter(2)).bound(1).reduction(Reduction.NEEDED_DEPARTURES).run();
        assertTrue(r.outcomes().size() > 1, r.outcomes().keySet().toString());
        assertTrue(r.clean());
    }

    /**
     * A search whose thread is interrupted (a test's time limit does that) stops there and says so. Was, on one thread:
     * each run after it given up at once, taken for equivalent to another, and the search complete.
     */
    @Test
    void anInterruptedSearchIsNotComplete() {
        for (int threads : new int[] {1, 4}) {
            for (int at : new int[] {0, 3}) {
                java.util.concurrent.atomic.AtomicInteger runs = new java.util.concurrent.atomic.AtomicInteger();
                Thread search = Thread.currentThread();
                if (at == 0) {
                    search.interrupt();
                }
                SearchResult r = Explorer.of(main -> {
                            if (runs.incrementAndGet() == at) {
                                search.interrupt();
                            }
                            for (int t = 0; t < 3; t++) {
                                main.spawn("t" + t, c -> {
                                    c.step(Op.change("write", "x"));
                                    c.step(Op.change("write", "x"));
                                });
                            }
                        })
                        .bound(2)
                        .threads(threads)
                        .run();
                String which = threads + " threads, interrupted at run " + at;
                assertTrue(Thread.interrupted(), which); // Left for whoever interrupted it, and cleared here.
                assertFalse(r.complete(), which);
                assertEquals("an interrupt", r.stopped(), which);
            }
        }
    }

    /**
     * The same when the interrupt comes with every run made already: the search's thread waits for none then, and used to
     * see an interrupt only as it waited. It could go on to make a run itself, which was given up and taken for equivalent to another.
     */
    @Test
    void anInterruptIsSeenWithNoRunToWaitFor() {
        java.util.concurrent.atomic.AtomicInteger runs = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean interrupted = new java.util.concurrent.atomic.AtomicBoolean();
        SearchResult r = Explorer.of(main -> {
                    runs.incrementAndGet();
                    for (int t = 0; t < 2; t++) {
                        main.spawn("t" + t, c -> c.step(Op.change("write", "x")));
                    }
                })
                .bound(1)
                .threads(4)
                .onProgress(java.time.Duration.ofNanos(1), p -> {
                    if (interrupted.compareAndSet(false, true)) {
                        // On the search's thread, before it counts a run: until the workers have none left to make.
                        for (int before = -1; before != runs.get(); ) {
                            before = runs.get();
                            java.util.concurrent.locks.LockSupport.parkNanos(200_000_000);
                        }
                        Thread.currentThread().interrupt();
                    }
                })
                .run();
        assertTrue(Thread.interrupted());
        assertFalse(r.complete(), r.toString());
        assertEquals("an interrupt", r.stopped());
    }

    /**
     * An interrupted run is over when {@code Engine.run} returns, as any other is: its threads have unwound. The search
     * looked at a run's choices while the run was still making them, which failed now and then.
     */
    @Test
    @Tag("reproducer")
    void anInterruptedRunHasNoThreadLeftRunning() {
        Thread caller = Thread.currentThread();
        java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean();
        Outcome o = Engine.run(ctx -> {
            running.set(true);
            try {
                caller.interrupt();
                for (long end = System.nanoTime() + 200_000_000; System.nanoTime() < end; ) {
                    Thread.onSpinWait(); // Between two steps, where the end of the run doesn't reach it.
                }
                ctx.step(Op.change("write", "x"));
            } finally {
                running.set(false);
            }
        }, new Config(Oracle.usual()));
        assertTrue(Thread.interrupted());
        assertEquals(Outcome.Kind.PRUNED, o.kind());
        assertFalse(running.get());
    }

    private static final Body FINISHES = ctx -> ctx.step(Op.change("write", "x"));

    /** A search that saw no outcome shows nothing: it isn't clean, as one whose limit stopped it at once isn't. */
    @Test
    void aSearchThatSawNothingIsNotClean() {
        SearchResult none = Explorer.of(FINISHES).bound(1).maxTime(java.time.Duration.ZERO).run();
        assertEquals(0, none.outcomes().size());
        assertFalse(none.clean());
        assertTrue(Explorer.of(FINISHES).bound(1).run().clean());
    }

    /** The longest limit there is was added to the clock and overflowed: a search with it made no run. */
    @Test
    void aVeryLongTimeLimitIsNone() {
        for (java.time.Duration d : java.util.List.of(java.time.Duration.ofNanos(Long.MAX_VALUE), java.time.Duration.ofSeconds(Long.MAX_VALUE))) {
            assertTrue(Explorer.of(FINISHES).bound(1).maxTime(d).run().complete(), d.toString());
        }
    }

    /** A second configure adds to the first, as a caller's adds to what a scenario's search has already. */
    @Test
    void configureAddsToWhatIsConfigured() {
        SearchResult r = Explorer.of(ctx -> {
            for (int i = 0; i < 100; i++) {
                ctx.step(Op.change("write", "x"));
            }
        }).configure(c -> c.stepLimit(10)).configure(c -> c.timeLimit(1_000_000_000)).bound(0).run();
        assertEquals(Outcome.Kind.STEP_LIMIT, r.outcomes().values().iterator().next().kind());
    }

    @Test
    void anOracleRefusesWhatIsNoProbabilityOrDepth() {
        for (double p : new double[] {30, -0.1, Double.NaN}) {
            assertThrows(IllegalArgumentException.class, () -> Oracle.random(7, p));
        }
        assertThrows(IllegalArgumentException.class, () -> Oracle.pct(7, 0, 100));
    }

    /** A run that was discarded isn't clean, but isn't a failure of the program's either: shrinking never ends at one. */
    @Test
    void aFailureIsNotShrunkToADiscardedRun() {
        Body p = ctx -> {
            int[] x = {0};
            Ctx other = ctx.spawn("other", c -> {
                c.step(Op.change("write", "x"));
                x[0]++;
                c.step(Op.change("write", "x"));
                x[0]++;
            });
            ctx.step(Op.use("read", "x"));
            int first = x[0];
            ctx.step(Op.use("read", "x"));
            int second = x[0];
            if (first == 1 && second == 2) {
                throw new IllegalStateException("one, then two");
            }
            ctx.engine().discardIf(() -> first != second);
            ctx.await(Op.use("join", "other"), () -> ctx.ended(other), Engine.NEVER);
        };
        Outcome failure = Explorer.of(p).bound(3).run().outcomes().values().stream()
                .filter(o -> o.kind() == Outcome.Kind.THREW).findFirst().orElseThrow();
        Shrinker.Result shrunk = Shrinker.shrink(p, failure.schedule(), o -> !o.clean());
        assertEquals(Outcome.Kind.THREW, shrunk.outcome().kind());
        assertEquals(failure.schedule().departures().size(), shrunk.schedule().departures().size());
    }
}
