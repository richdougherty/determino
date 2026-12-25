package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * The run's own code that isn't the program's (the oracle, a listener, a guard) throwing: the caller's failure,
 * given back to the caller once the run has unwound. Not the program's, as a {@code THREW} outcome once made it
 * look; and not a hang until the watchdog gave the run up.
 */
class EngineFailureTest {
    /** Two threads and a join: a choice or two, so the oracle is asked. */
    static Body two() {
        return main -> {
            Ctx a = main.spawn("a", t -> Toy.sleep(t, 5));
            Ctx b = main.spawn("b", t -> {});
            Toy.join(main, a);
            Toy.join(main, b);
            main.emit("done");
        };
    }

    private static IllegalStateException boom(String where) {
        return new IllegalStateException("a bug in " + where);
    }

    @Test
    void anOracleThatThrowsOnNextFailsTheCaller() {
        IllegalStateException bug = boom("the oracle's next");
        Oracle oracle = new Oracle() {
            @Override
            public int next(Choice.Next choice) {
                throw bug;
            }

            @Override
            public int resolve(Choice.Resolve choice) {
                return 0;
            }
        };
        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> Engine.run(two(), new Config(oracle)));
        assertSame(bug, thrown);
        // Unwound: the next run, on the same threads' carriers, is whole.
        assertEquals("done", Engine.run(two(), new Config(Oracle.usual())).label());
    }

    @Test
    void anOracleThatThrowsOnResolveFailsTheCaller() {
        IllegalStateException bug = boom("the oracle's resolve");
        Body choose = main -> {
            main.choose("a choice", java.util.List.of("a", "b"), 0.5);
            main.emit("done");
        };
        Oracle oracle = new Oracle() {
            @Override
            public int next(Choice.Next choice) {
                return 0;
            }

            @Override
            public int resolve(Choice.Resolve choice) {
                throw bug;
            }
        };
        assertSame(bug, assertThrows(IllegalStateException.class, () -> Engine.run(choose, new Config(oracle))));
    }

    @Test
    void aListenerThatThrowsFailsTheCaller() {
        IllegalStateException bug = boom("a listener");
        Engine.Listener listener = agent -> {
            throw bug;
        };
        assertSame(bug, assertThrows(IllegalStateException.class, () -> Engine.run(two(), new Config(Oracle.usual()).listening(listener))));
    }

    /** The run is none of the program's, as a value was guessed that nothing made: what a guard makes of it is no failure. */
    @Test
    void aGuardThatThrowsInARunToDiscardEndsIt() {
        for (int asked : new int[] {1, 2}) { // By the loop, and by the thread as it goes on.
            int[] times = new int[1];
            Body waits = main -> {
                main.engine().discardIf(() -> true);
                main.await(
                        Op.use("wait", "flag"),
                        () -> {
                            if (++times[0] == asked) {
                                throw boom("a guard");
                            }
                            return true;
                        },
                        Engine.NEVER);
            };
            assertEquals(Outcome.Kind.PRUNED, Engine.run(waits, new Config(Oracle.usual())).kind());
        }
    }

    @Test
    void aGuardThatThrowsFailsTheCaller() {
        IllegalStateException bug = boom("a guard");
        Body waits = main -> {
            main.await(Op.use("wait", "flag"), () -> {
                throw bug;
            }, Engine.NEVER);
            main.emit("done");
        };
        assertSame(bug, assertThrows(IllegalStateException.class, () -> Engine.run(waits, new Config(Oracle.usual()))));
    }

    /**
     * A program deep in a recursion runs out of stack wherever its next call is: in the engine's dispatch, the
     * StackOverflowError is the program's, as at any call, not a bug of the caller's. The guard
     * stands in for the dispatch's last frame.
     */
    @Test
    void aStackOverflowInTheEngineSDispatchIsTheProgramS() {
        boolean[] once = {true};
        Body deep = main -> {
            try {
                main.await(Op.use("wait", "flag"), () -> {
                    if (once[0]) {
                        once[0] = false;
                        throw new StackOverflowError();
                    }
                    return true;
                }, Engine.NEVER);
                main.emit("no overflow");
            } catch (StackOverflowError e) {
                main.emit("caught");
            }
        };
        assertEquals("caught", Engine.run(deep, new Config(Oracle.usual())).label());
    }

    @Test
    void aProgramSThrowableThatThrowsWhenAskedForItsMessageIsStillReported() {
        // Before: the detail said the throwable itself, whose getMessage() threw again, and the run was never ended.
        Body faulty = main -> {
            throw new IllegalStateException("a message") {
                @Override
                public String getMessage() {
                    throw new IllegalStateException("no message for you");
                }
            };
        };
        Outcome o = Engine.run(faulty, new Config(Oracle.usual()));
        assertEquals(Outcome.Kind.THREW, o.kind());
        assertTrue(o.label().startsWith("THREW(main: "), o.label());
    }

    @Test
    void aFresheningThatThrowsDoesNotCostTheThreadItsRun() throws Exception {
        // The layer's hook runs on a carrier before the thread it carries; one that threw left the thread never
        // run, and the watchdog gave the run up seconds later.
        Runnable previous = Carrier.beforeReuse;
        java.util.concurrent.atomic.AtomicBoolean ran = new java.util.concurrent.atomic.AtomicBoolean();
        Engine.beforeCarrierIsReused(() -> {
            ran.set(true);
            throw new IllegalStateException("the freshening's bug");
        });
        try {
            Outcome o = Engine.run(two(), new Config(Oracle.usual()));
            assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
            assertEquals("done", o.label());
            assertTrue(ran.get(), "the hook ran on a carrier");
        } finally {
            Engine.beforeCarrierIsReused(previous);
        }
    }

    @Test
    void aProgramThatThrowsIsStillTheProgramS() {
        Body faulty = main -> {
            throw new IllegalStateException("the program's");
        };
        Outcome o = Engine.run(faulty, new Config(Oracle.usual()));
        assertEquals(Outcome.Kind.THREW, o.kind());
        assertEquals("THREW(main: java.lang.IllegalStateException: the program's)", o.label().strip());
    }
}
