package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.hooks.ShutdownHooks;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Shutdown hooks run at {@code System.exit} and at the last non-daemon thread's end, concurrently with what still runs;
 * {@code halt} skips them; an exit from within a hook blocks; what still runs when an exit's hooks are done is killed;
 * with {@code shutdownHooks(false)} hooks register but never run.
 *
 * <p>The example's hooks print with {@code print} and no newline, so the expected output is the joined lines.
 */
@Tag("reproducer")
class ShutdownHooksTest {
    private static Outcome run(String variant) {
        return run(variant, Scenario.of(ShutdownHooks.class, "scenario", variant).memoryModel(MemoryModel.JMM), Oracle.usual());
    }

    private static Outcome run(String variant, Scenario s, Oracle oracle) {
        return s.run(oracle);
    }

    private static String out(Outcome o) {
        return String.join("", o.output());
    }

    @Test
    void aHookRunsAtSystemExitAndSeesWhatCameBefore() {
        Outcome o = run("EXIT");
        assertEquals(Outcome.Kind.EXITED, o.kind(), o.label());
        assertEquals("status 3", o.detail());
        assertEquals("hook saw written=true", out(o));
    }

    @Test
    void whatIsStillRunningAtTheExitIsKilled() {
        // The spinner never finishes on its own.
        Outcome o = run("EXIT");
        assertEquals(Outcome.Kind.EXITED, o.kind(), o.label());
        assertEquals("status 3", o.detail());
    }

    @Test
    void haltSkipsTheHooks() {
        Outcome o = run("HALT");
        assertEquals(Outcome.Kind.EXITED, o.kind(), o.label());
        assertEquals("status 4", o.detail());
        assertEquals("", out(o));
    }

    @Test
    void aHookRunsAtTheNaturalEndToo() {
        Outcome o = run("NATURAL");
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        assertEquals("worker hook ran at the natural endmain done", out(o));
    }

    @Test
    void aRemovedHookDoesNotRun() {
        Outcome o = run("REMOVE");
        assertEquals("status 0", o.detail(), o.label());
        assertEquals("removed=true ", out(o));
    }

    @Test
    void aHookAddedDuringShutdownIsRejected() {
        Outcome o = run("LATE");
        assertEquals("status 0", o.detail(), o.label());
        assertEquals("late hook rejected ", out(o));
    }

    @Test
    void anExitFromWithinAHookBlocksAndTheOthersStillRun() {
        Outcome o = run("EXIT_IN_HOOK");
        assertEquals(Outcome.Kind.DEADLOCK, o.kind(), o.label());
        assertTrue(o.label().contains("exit"), o.label());
        assertEquals("other hook ran ", out(o));
    }

    @Test
    void everyHookRunsBeforeAnExitEnds() {
        Scenario s = Scenario.of(ShutdownHooks.class, "scenario", "TWO_HOOKS").memoryModel(MemoryModel.JMM);
        for (long seed = 0; seed < 40; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.3));
            assertEquals("status 0", o.detail(), "seed " + seed);
            assertTrue(out(o).equals("A B ") || out(o).equals("B A "), "seed " + seed + ": " + o.label());
        }
    }

    @Test
    void exitMinusOneIsAnExitToo() {
        Outcome o = run("TWO_HOOKS_MINUS_ONE");
        assertEquals(Outcome.Kind.EXITED, o.kind(), o.label());
        assertEquals("status -1", o.detail());
    }

    @Test
    void whatTheRegistrarDidHappensBeforeItsHook() {
        for (Scenario s : new Scenario[] {Scenario.of(ShutdownHooks.class, "scenario", "REGISTRAR").memoryModel(MemoryModel.JMM),
                Scenario.of(ShutdownHooks.class, "scenario", "REGISTRAR").memoryModel(MemoryModel.ARM64)}) {
            for (long seed = 0; seed < 60; seed++) {
                // main's result is recorded when main returns: before the hook if the registrar is still running then.
                String got = out(s.run(Oracle.random(seed, 0.3)));
                assertTrue(got.equals("okmain done") || got.equals("main doneok"), "seed " + seed + ": " + got);
            }
        }
    }

    /**
     * Two threads end after main has returned, one of them having registered a hook: whoever is last runs it, in every
     * schedule. Was: where both were about to end, each left it to the other, and it never ran.
     * Accepted: the thread that runs the hooks is alive while they run, where the JVM's last thread has gone by then (a
     * thread of the JVM's own starts them). A hook that waits for that thread would wait for good.
     */
    @Test
    void aHookRegisteredAsTheOthersEndRunsInEverySchedule() {
        var all = Scenario.of(ShutdownHooks.class, "scenario", "REGISTERED_AS_OTHERS_END")
                .search()
                .bound(2)
                .reduction(nz.rd.determino.run.Reduction.NONE)
                .run();
        assertTrue(all.complete(), all.summary());
        for (String outcome : all.outcomes().keySet()) {
            assertTrue(outcome.contains("hook ran"), all.outcomes().keySet().toString());
        }
        assertTrue(all.outcomes().keySet().stream().anyMatch(o -> o.contains("registrar alive true")));
    }

    /**
     * A daemon registers a hook as main returns: before main has looked for hooks, or too late. Was: no step said that main
     * looked, and a search with a reduction said the hook could never run.
     */
    @Test
    void aSearchFindsAHookRegisteredJustInTime() {
        Scenario s = Scenario.of(ShutdownHooks.class, "scenario", "REGISTERED_BY_A_DAEMON");
        var all = s.search().bound(2).reduction(nz.rd.determino.run.Reduction.NONE).run();
        assertEquals(java.util.Set.of("main done", "hook ran main done"), all.outcomes().keySet());
        assertEquals(all.outcomes().keySet(), s.search().bound(2).run().outcomes().keySet());
        assertEquals(all.outcomes().keySet(), s.search().run().outcomes().keySet());
    }

    @Test
    void aHookCannotBeAddedTwiceOrBeNull() {
        assertEquals("duplicate rejected null rejected ran main done", out(run("DUPLICATE")));
    }

    @Test
    void withoutHooksTheyRegisterButNeverRun() {
        Outcome o = run("OFF", Scenario.of(ShutdownHooks.class, "scenario", "OFF").memoryModel(MemoryModel.JMM).shutdownHooks(false), Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        assertEquals("removed=true added", out(o)); // No hook ran.
        Outcome exit = run("EXIT", Scenario.of(ShutdownHooks.class, "scenario", "EXIT").memoryModel(MemoryModel.JMM).shutdownHooks(false), Oracle.usual());
        assertEquals("status 3", exit.detail(), exit.label());
        assertEquals("", out(exit));
    }

    @Test
    void hooksRegisterAndRemove() {
        // With hooks on, both remaining hooks run at the end.
        Outcome o = run("OFF");
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        assertTrue(out(o).startsWith("removed=true "), o.label());
        assertTrue(o.label().endsWith("added"), o.label());
    }

    /**
     * A daemon's exit races with the program's natural end. Whichever begins first runs the hooks, once; an exit that has
     * begun ends the program with its status, though the last thread that isn't a daemon ends meanwhile.
     */
    @Test
    void anExitOnceBegunEndsTheProgram() {
        for (var reduction : new Reduction[] {Reduction.NONE, Reduction.NEEDED_DEPARTURES}) {
            var r = Scenario.of(ShutdownHooks.class, "scenario", "DAEMON_EXITS").search().bound(3).reduction(reduction).run();
            assertTrue(r.complete(), r.summary());
            var ends = new java.util.TreeSet<String>();
            r.outcomes().values().forEach(o -> ends.add(o.kind() + " " + out(o).replace("main done", "")));
            assertEquals(java.util.Set.of("EXITED hook", "FINISHED hook"), ends, reduction.toString());
        }
    }

    /** What a process's {@code File.deleteOnExit} leaves for the next one on its machine: nothing, unless it was halted. */
    @Test
    @Tag("reproducer")
    void filesNamedToBeDeletedOnExitGoAfterTheHooks() {
        String gone = "left: false false false";
        assertEquals("the hook sees the lock: true " + gone, afterwards("work", "returns"));
        assertEquals("the hook sees the lock: true " + gone, afterwards("work", "exit"));
        assertEquals("left: true true false", afterwards("work", "halt"));
        assertEquals(gone, afterwards("workWithoutAHook"));
    }

    private static String afterwards(String method, Object... args) {
        String program = examples.io.DeletesOnExit.class.getName();
        return Cluster.of(examples.io.DeletesOnExit.class)
                .node(Cluster.Node.of("first", program, method, args).host("machine"))
                .node(Cluster.Node.of("second", program, "look").host("machine"))
                .run(nz.rd.determino.run.Oracle.usual(), h -> {
                    h.start("first");
                    h.sleep(java.time.Duration.ofSeconds(1));
                    h.start("second");
                    h.sleep(java.time.Duration.ofSeconds(1));
                })
                .label()
                .strip();
    }
}
