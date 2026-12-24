package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/** The report of a run that stalled ({@link Outcome#stall}). */
class StallReportTest {
    /**
     * "The last N steps before the end" counts the run's steps since the loop's last back-edge. It used to subtract
     * the looping thread's own step count from the run's, which is far off when other threads have stepped too.
     */
    @Test
    void aBackEdgeIsCountedInTheRunsStepsBeforeTheEnd() {
        Object x = "x", y = "y";
        Body program = main -> {
            Body looper = t -> {
                while (true) {
                    t.step(Op.change("write", x));
                    t.loop("Looper.run");
                }
            };
            main.spawn("looper", looper);
            while (true) {
                main.step(Op.change("write", y));
            }
        };
        // Each thread passed over at most twice in a row: they take turns, so the looper's own steps are about half
        // the run's.
        Engine.Fairness takeTurns = new Engine.Fairness(2, 2, 2, 1_000_000, 1_000);
        Outcome o = Engine.run(program, new Config(Oracle.usual()).fairness(takeTurns).stepLimit(2_000));
        assertEquals(Outcome.Kind.STEP_LIMIT, o.kind());
        Matcher m = Pattern.compile("loop at Looper.run .*?, the last (\\d+) steps before the end").matcher(o.stall());
        assertTrue(m.find(), o.stall());
        int before = Integer.parseInt(m.group(1));
        assertTrue(before >= 0 && before < 10, before + " steps before the end, in\n" + o.stall());
    }

    private record Named(String rule) implements Engine.LoopSite {
        @Override
        public String toString() {
            return rule;
        }
    }

    /**
     * The rules it suggests, which a run's recovery tries in their order, begin with the loops that still go round: not with
     * one that a thread, held back since, went round once at the start.
     */
    @Test
    void theLoopsThatStillGoRoundAreSuggestedFirst() {
        Body program = main -> {
            main.spawn("worker", t -> {
                while (true) {
                    t.step(Op.change("write", "y"));
                    t.loop(new Named("Worker#run[1]"));
                }
            });
            for (int i = 0; i < 2; i++) {
                main.step(Op.change("write", "x"));
                main.loop(new Named("Main#early[1]"));
            }
            main.await(Op.use("wait", "z"), () -> false, Engine.NEVER);
        };
        Outcome o = Engine.run(program, new Config(Oracle.usual()).stepLimit(2_000));
        assertEquals(Outcome.Kind.STEP_LIMIT, o.kind());
        assertEquals(List.of("Worker#run[1]", "Main#early[1]"), o.stallRules());
    }

    /**
     * A run that is only long says how to let it take more steps: a big library's start is no loop that waits, and a
     * report on loops alone sends the reader the wrong way. A thread left alone waits for no other, and the report says so.
     */
    @Test
    void itSaysHowToRaiseTheLimit() {
        Body longRun = main -> {
            while (true) {
                main.step(Op.change("write", "x"));
            }
        };
        String alone =
                Engine.run(longRun, new Config(Oracle.usual()).stepLimit(100)).stall();
        assertTrue(alone.contains("Only one thread is left"), alone);
        assertTrue(alone.contains("stepLimit(20_000_000)"), alone);

        Body two = main -> {
            main.spawn("other", longRun);
            longRun.run(main);
        };
        String both = Engine.run(two, new Config(Oracle.usual()).stepLimit(100)).stall();
        assertTrue(both.contains("The run may only be long."), both);
    }
}
