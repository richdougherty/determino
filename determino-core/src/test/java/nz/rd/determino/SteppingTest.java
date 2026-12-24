package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Stepper;
import org.junit.jupiter.api.Test;

/** A run driven from outside a stop at a time. */
class SteppingTest {
    private static Scenario hello() {
        return Scenario.main(examples.HelloWorld.class);
    }

    private static Scenario threads() {
        return Scenario.main(examples.HelloWorldThreads.class);
    }

    @Test
    void steppingWithTheUsualIsTheUsualRun() {
        Outcome usual = threads().run(Oracle.usual());
        try (Stepper run = threads().start()) {
            int stops = 0;
            while (run.pending() != null) {
                run.next();
                stops++;
            }
            assertTrue(stops > 0);
            assertEquals(usual.label(), run.outcome().label());
            assertEquals(0, run.schedule().departures().size());
        }
    }

    @Test
    void everyStepShowsEachPrintBeforeItHappens() {
        try (Stepper run = hello().startAtEveryStep()) {
            List<Integer> printedBefore = new ArrayList<>();
            for (Stepper.Stop s = run.pending(); s != null; s = run.next()) {
                if (s instanceof Stepper.Stop.Step st && st.agent().what().equals("print")) {
                    printedBefore.add(run.output().size());
                }
            }
            assertEquals(List.of(0, 1), printedBefore);
            assertEquals(List.of("Hello, world!", "Goodbye, world!"), run.outcome().output());
            assertEquals(Outcome.Kind.FINISHED, run.outcome().kind());
        }
    }

    @Test
    void worldBeforeHelloByHandAndItReplays() {
        Scenario s = threads();
        Outcome o;
        List<String> seen = new ArrayList<>();
        try (Stepper run = s.start()) {
            // By hand: t.1, the second thread started (it prints "world"), goes whenever it can, until it has printed.
            for (Stepper.Stop at = run.pending(); at != null && run.output().isEmpty(); ) {
                seen.add(String.valueOf(at));
                at = at.offers("t.1") ? run.step("t.1") : run.next();
            }
            assertEquals(List.of("world"), run.output(), String.join("\n", seen));
            o = run.finish();
        }
        assertEquals(Outcome.Kind.FINISHED, o.kind());
        assertEquals(List.of("world", "hello"), o.output());
        assertFalse(o.schedule().departures().isEmpty());
        Outcome again = s.replay(o.schedule());
        assertEquals(o.label(), again.label());
        assertEquals(o.schedule(), again.schedule());
    }

    @Test
    void onlyAnEnabledAgentCanBeChosen() {
        try (Stepper run = threads().start()) {
            assertThrows(IllegalArgumentException.class, () -> run.step("nobody"));
        }
    }

    @Test
    void abortMidRunLeavesNoThreads() throws InterruptedException {
        Stepper run = threads().startAtEveryStep();
        run.next();
        run.next();
        assertNotNull(run.pending());
        Outcome o = run.abort();
        assertEquals(Outcome.Kind.PRUNED, o.kind());
        assertNull(run.pending());
        long deadline = System.currentTimeMillis() + 5000;
        List<String> live;
        do {
            live = Thread.getAllStackTraces().keySet().stream().filter(Thread::isAlive).map(Thread::getName)
                    .filter(n -> n.startsWith("determino-")).toList();
            if (live.isEmpty()) {
                break;
            }
            Thread.sleep(20);
        } while (System.currentTimeMillis() < deadline);
        assertEquals(List.of(), live);
    }

    @Test
    void aCallerMayThinkForLonger() throws InterruptedException {
        try (Stepper run = threads().start()) {
            Thread.sleep(1500); // Past the engine's check for threads blocked outside its control.
            assertEquals(Outcome.Kind.FINISHED, run.finish().kind());
        }
    }
}
