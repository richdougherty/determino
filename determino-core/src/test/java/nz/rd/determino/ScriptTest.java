package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.BlockedNotEnded;
import java.util.List;
import examples.Calls;
import examples.StoreBufferingAfterWork;
import examples.TimeoutDuringWork;
import examples.arrays.WeakCas;
import examples.litmus.Litmus;
import examples.promise.Scenarios;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Schedule;
import java.util.function.Supplier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Races in the toy Scala promise, the first of {@code PromiseDrivenTest}'s windows, scripted against what a thread
 * is about to do instead of where its stack is.
 */
class ScriptTest {
    private static final Script.Condition ADDER_ABOUT_TO_CAS =
            Script.at("DefaultPromise.dispatchOrAddCallbacks").and(Script.about("AtomicReference."));

    private static String run(Script script, String scenario, String bug) {
        Outcome o = Scenario.of(Scenarios.class, scenario, bug).run(script);
        script.assertFinished();
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.detail() + " " + script.log());
        return o.label();
    }

    private static Script completeUnderTheAdder() {
        return new Script().runUntil("adder", ADDER_ABOUT_TO_CAS).runToEnd("completer").runToEnd("adder");
    }

    @Test
    void completionUnderAnAddersFeet() {
        assertEquals("cb=Success[value=42]x1 completed=true", run(completeUnderTheAdder(), "drivenCallback", "NONE"));
        assertEquals("completed=false", run(completeUnderTheAdder(), "drivenCallback", "LOST_CALLBACK"));
    }

    @Test
    void linkingUnderAnAddersFeet() {
        Script script = new Script().runUntil("adder", ADDER_ABOUT_TO_CAS).runToEnd("worker-0").runToEnd("adder").runToEnd("completer");
        assertEquals("inner=Success[value=7]x1 outer=Success[value=7]x1 innerState=Link outer=Success[value=7]",
                run(script, "drivenLinking", "NONE"));
    }

    @Test
    void completionBetweenFindingTheRootAndLinking() {
        Script script = new Script()
                .runUntil("worker-0", Script.at("DefaultPromise.linkRootOf").and(Script.about("AtomicReference.compareAndSet")))
                .runToEnd("completer").runToEnd("worker-0").runToEnd("adder");
        assertEquals("inner=Success[value=7]x1 outer=Success[value=7]x1 innerState=Try outer=Success[value=7]",
                run(script, "drivenLinking", "NONE"));
    }

    private static Outcome latch(Script script) {
        Outcome o = Scenario.of(BlockedNotEnded.class, "run").treat(Treatment.UNDER_TEST, "java.util.concurrent.**").run(script);
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.detail() + " " + script.log());
        return o;
    }

    @Test
    void runUntilBlockedStopsAThreadWhereItWaits() {
        Script script = new Script().runUntilBlocked("W", Script.under("CountDownLatch.await")).runToEnd("M");
        assertEquals("M saw W done: false", latch(script).label(), script.log().toString());
        script.assertFinished();
    }

    @Tag("reproducer")
    @Test
    void runUntilBlockedFailsWhenTheThreadEndsWithoutBlocking() {
        // M counts down first: W's await returns at once.
        Script script = new Script().runToEnd("M").runUntilBlocked("W");
        latch(script);
        AssertionError e = assertThrows(AssertionError.class, script::assertFinished);
        assertTrue(e.getMessage().contains("W ended without blocking anywhere"), e.getMessage());
    }

    @Test
    void runUntilBlockedPassesOverABlockWhereTheConditionDoesNotHold() {
        // W blocks in the await, not in a join: M, which no step names, runs and lets it go on to its end.
        Script script = new Script().runUntilBlocked("W", Script.about("join"));
        latch(script);
        AssertionError e = assertThrows(AssertionError.class, script::assertFinished);
        assertTrue(e.getMessage().contains("W ended without blocking about to join"), e.getMessage());
    }

    @Test
    void underMatchesAFrameAtAnyDepthTheJdksIncluded() {
        // The step W waits to take is a park, deep in the latch's own code: in() sees only the program's frame.
        Script script = new Script()
                .runUntilBlocked("W", Script.about("park").and(Script.under("AbstractQueuedSynchronizer.acquireSharedInterruptibly")))
                .runToEnd("M");
        latch(script);
        script.assertFinished();
        assertTrue(script.log().get(0).startsWith("W is blocked about to park and under "), script.log().toString());
    }

    // ---- resolve choices: which write a read sees, a spurious failure, a store kept in its buffer ----

    private static Scenario litmus(String test, MemoryModel model) {
        return Scenario.of(Litmus.class, test).edition(Edition.E2026_12_MINIMAL).memoryModel(model);
    }

    private static String finished(Scenario s, Script script) {
        Outcome o = s.run(script);
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.detail() + " " + script.log());
        script.assertFinished();
        return o.label();
    }

    /** {@code sees} makes a read see an older write, named by its value; {@code on} names an instance's field by class. */
    @Test
    void seesMakesAReadSeeAnOlderWrite() {
        Script usual = new Script().runToEnd("T1").runToEnd("T2");
        assertEquals("0 1", finished(litmus("SB", MemoryModel.JMM), usual));
        Script stale = new Script().runToEnd("T1").sees("T2", Script.on("Shared.x"), "0").runToEnd("T2");
        assertEquals("0 0", finished(litmus("SB", MemoryModel.JMM), stale), stale.log().toString());
        assertTrue(stale.log().stream().anyMatch(l -> l.startsWith("T2 saw 0: read of Shared@")), stale.log().toString());
    }

    /** A choice the run never offers leaves the script unfinished. */
    @Test
    void aChoiceNeverMadeLeavesTheScriptUnfinished() {
        Script script = new Script().runToEnd("T1").sees("T2", Script.on("Shared.y"), "7").runToEnd("T2");
        Outcome o = litmus("SB", MemoryModel.JMM).run(script);
        assertEquals("0 1", o.label());
        AssertionError e = assertThrows(AssertionError.class, script::assertFinished);
        assertTrue(e.getMessage().contains("T2 sees 7"), e.getMessage());
    }

    /** {@code choose} takes a resolve choice's option by its name: here a weak compare-and-set's spurious failure. */
    @Test
    void chooseTakesAnOptionByName() {
        Scenario s = Scenario.of(WeakCas.class, "cas", "vh:weakCompareAndSet")
                .memoryModel(MemoryModel.X86_64)
                .spuriousCasFailures();
        assertEquals("true 1", finished(s, new Script()));
        Script fail = new Script().choose("main", Script.about("VarHandle.weakCompareAndSet"), "fails spuriously");
        assertEquals("false 0", finished(s, fail), fail.log().toString());
    }

    /**
     * {@code holdStores} keeps a thread's stores in its buffer under X86_64 for as long as the steps last: store
     * buffering's 0 0, with T1's store to x still buffered when T2 reads x after 20 stores of its own. T1 is stopped
     * where it would drain its buffer at its end. Without the hold, fairness lets the store reach memory after T1's
     * buffer has been passed over a few times, however the script holds T1.
     */
    @Test
    void holdStoresKeepsAStoreBufferedUnderTso() {
        Scenario sb = Scenario.of(StoreBufferingAfterWork.class, "run", 20)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(MemoryModel.X86_64);
        Script held = new Script()
                .holdStores("T1")
                .runUntil("T1", Script.about("store reaches memory"))
                .runToEnd("T2")
                .runToEnd("T1");
        assertEquals("0 0", finished(sb, held), held.log().toString());
        Script notHeld = new Script().runUntil("T1", Script.about("store reaches memory")).runToEnd("T2").runToEnd("T1");
        assertEquals("0 1", finished(sb, notHeld), notHeld.log().toString());
    }

    /**
     * What a script does today with a thread it holds for long: once the others have taken 20,000 steps without it, it
     * steps as in any run, and the log says so. T1 is held before its store to x while T2 works and then reads x: 0,
     * if T1 was held to T2's end. (Found guiding Spring Kafka's pause across a rebalance: the held thread ran on, and
     * nothing said why. To hold it for as long as the script says, a schedule must record that the run did.)
     */
    @Test
    @Tag("reproducer")
    void aThreadHeldForTooLongStepsAndTheLogSaysSo() {
        for (int work : new int[] {1_000, 30_000}) {
            Scenario sb = Scenario.of(StoreBufferingAfterWork.class, "run", work).edition(Edition.E2026_12_MINIMAL);
            Script script = new Script()
                    .runUntil("T1", Script.on("StoreBufferingAfterWork.x"))
                    .runToEnd("T2")
                    .runToEnd("T1");
            String saw = finished(sb, script);
            boolean ranOn = script.log().stream().anyMatch(l -> l.startsWith("held thread T1 took a step"));
            assertEquals(work > 20_000, ranOn, script.log().toString());
            assertEquals(ranOn ? "1 1" : "1 0", saw, script.log().toString());
        }
    }

    /** A replayed hold that is never let go where its schedule says (a schedule shrunk past it, say) diverges. */
    @Test
    void aHoldNotLetGoWhereItsScheduleSaysDiverges() {
        Scenario sb = Scenario.of(StoreBufferingAfterWork.class, "run", 20)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(MemoryModel.X86_64);
        Script held = new Script()
                .holdStores("T1")
                .runUntil("T1", Script.about("store reaches memory"))
                .runToEnd("T2")
                .runToEnd("T1");
        nz.rd.determino.run.Schedule s = sb.run(held).schedule();
        assertTrue(!s.holds().isEmpty(), s.toString());
        assertEquals("0 0", sb.replay(s).label());
        java.util.List<nz.rd.determino.run.Schedule.Hold> moved = new java.util.ArrayList<>();
        for (nz.rd.determino.run.Schedule.Hold h : s.holds()) {
            moved.add(new nz.rd.determino.run.Schedule.Hold(
                    h.agent(), h.from(), new nz.rd.determino.run.Choice.Key(h.agent(), 1_000_000, -1), h.description()));
        }
        nz.rd.determino.run.Schedule never = new nz.rd.determino.run.Schedule(
                s.departures(), s.assumed(), s.options(), s.edition(), s.engine(), moved);
        Outcome o = sb.replay(never);
        assertEquals(Outcome.Kind.DIVERGED, o.kind(), o.toString());
    }

    /**
     * {@code drainStores} lets a thread's buffered stores reach memory while the thread stays put. T2 is ready to
     * store y; T1 stores x and stops before reading y; T2, with no work of its own, reads x before fairness drains
     * T1's buffer, so under X86_64 it reads 0 ({@code "1 0"}). With T1's stores drained first, T2 reads 1. Under JMM,
     * with no buffers, it does nothing; it doesn't combine with {@code holdStores}. (Found guiding JCTools'
     * SingleWriterHashSet duplicate read, whose reader reaches the slot in a few steps.)
     */
    @Test
    void drainStoresLetsBufferedStoresReachMemoryNow() {
        Scenario tso = Scenario.of(StoreBufferingAfterWork.class, "run", 0)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(MemoryModel.X86_64);
        Script quick = new Script()
                .runUntil("T2", Script.on("StoreBufferingAfterWork.y"))
                .runUntil("T1", Script.on("StoreBufferingAfterWork.y"))
                .runToEnd("T2")
                .runToEnd("T1");
        assertEquals("1 0", finished(tso, quick), quick.log().toString());
        Supplier<Script> drained = () -> new Script()
                .runUntil("T2", Script.on("StoreBufferingAfterWork.y"))
                .runUntil("T1", Script.on("StoreBufferingAfterWork.y"))
                .drainStores("T1")
                .runToEnd("T2")
                .runToEnd("T1");
        Script tsoDrained = drained.get();
        assertEquals("1 1", finished(tso, tsoDrained), tsoDrained.log().toString());
        assertTrue(tsoDrained.log().contains("T1's stores are in memory"), tsoDrained.log().toString());
        Script jmm = drained.get();
        assertEquals("1 1", finished(tso.memoryModel(MemoryModel.JMM), jmm), jmm.log().toString());
        assertThrows(IllegalArgumentException.class, () -> new Script().holdStores("T1").drainStores("T1"));
        assertThrows(IllegalArgumentException.class, () -> new Script().drainStores("T1").holdStores("T1"));
    }

    /**
     * A held store is no departure, but the schedule of a run under {@code holdStores} records the hold (a
     * {@code hold buffer of ...} line), and replayed from that alone, its text included, the buffer is held as it was.
     */
    @Test
    void aHeldRunsScheduleReplaysTheHold() {
        Scenario sb = Scenario.of(StoreBufferingAfterWork.class, "run", 20)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(MemoryModel.X86_64);
        Script held = new Script()
                .holdStores("T1")
                .runUntil("T1", Script.about("store reaches memory"))
                .runToEnd("T2")
                .runToEnd("T1");
        Outcome o = sb.run(held);
        assertEquals("0 0", o.label());
        String text = o.schedule().text();
        assertTrue(text.contains("\nhold buffer of "), text);
        assertEquals("0 0", sb.replay(o.schedule()).label(), text);
        assertEquals("0 0", sb.replay(Schedule.parse(text)).label(), text);
    }

    /** A strict replay that never reaches a recorded hold's first choice diverges, as for a departure it never reaches. */
    @Test
    void aReplayThatNeverReachesAHoldDiverges() {
        Scenario sb = Scenario.of(StoreBufferingAfterWork.class, "run", 20)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(MemoryModel.X86_64);
        Outcome o = sb.run(new Script()
                .holdStores("T1")
                .runUntil("T1", Script.about("store reaches memory"))
                .runToEnd("T2")
                .runToEnd("T1"));
        String edited = o.schedule().text() + "hold buffer of t.1 from t.1#9999\t# added by hand\n";
        Outcome again = sb.replay(Schedule.parse(edited));
        assertEquals(Outcome.Kind.DIVERGED, again.kind(), again.label());
        assertTrue(
                again.detail().startsWith(
                        "the run ended without reaching t.1#9999, where buffer of t.1 was held (when recorded: added by hand)"),
                again.detail());
    }

    /**
     * A script lets T1's 10 ms sleep run out while it holds T2 mid-work: the clock goes before T2, which could run, a
     * departure only {@code busyTime} allows. {@code Scenario.run(Script)} turns it on, under an edition that leaves it
     * off too; the schedule's options say so, and a replay turns it on.
     */
    @Test
    void aClockDepartureInAScriptedRunReplays() {
        Scenario s = Scenario.of(TimeoutDuringWork.class, "run", 5).edition(Edition.E2026_12_MINIMAL);
        assertEquals("not seen", s.run(Oracle.usual()).label());
        Script script = new Script()
                .runUntil("T2", Script.on("TimeoutDuringWork.z"), 2)
                .runUntilEnded("T1")
                .runToEnd("T2");
        Outcome o = s.run(script);
        script.assertFinished();
        assertEquals("seen", o.label(), script.log().toString());
        assertTrue(o.schedule().text().contains("-> clock"), o.schedule().text());
        assertTrue(Option.busyTimeOn(o.schedule().options()), o.schedule().options());
        assertEquals("seen", s.replay(o.schedule()).label(), o.schedule().text());
        assertEquals("seen", s.replay(Schedule.parse(o.schedule().text())).label(), o.schedule().text());
    }

    /** {@code on("Class.field")} is any instance's field; the full target, one instance's. */
    @Test
    void onNamesAnInstanceFieldByItsClass() {
        assertEquals("MpscArrayQueue.consumerIndex", Script.withoutInstance("MpscArrayQueue@t.0#1.consumerIndex"));
        assertEquals("Shared.x", Script.withoutInstance("Shared@t#12.x"));
        assertEquals("RacyCounter.count", Script.withoutInstance("RacyCounter.count"));
    }

    /**
     * {@code calls} counts calls, {@code under} steps: the third call of add has two calls done before it, where the
     * third step under add is the second call's read.
     */
    @Test
    void callsCountsCallsWhereUnderCountsSteps() {
        Script byCalls = new Script()
                .runUntil("adder", Script.calls("Calls.add"), 3)
                .runToEnd("reader")
                .runToEnd("adder");
        assertEquals("seen 2", finished(Scenario.of(Calls.class, "main"), byCalls), byCalls.log().toString());
        Script bySteps = new Script()
                .runUntil("adder", Script.under("Calls.add"), 3)
                .runToEnd("reader")
                .runToEnd("adder");
        assertEquals("seen 1", finished(Scenario.of(Calls.class, "main"), bySteps), bySteps.log().toString());
    }

    /**
     * A nested class's method is named either way, {@code "Nested$Box.bump"} or {@code "Box.bump"}, by at, in, calls
     * and under: before, {@code "Box.bump"} matched nothing, and a script stopping there never finished.
     */
    @Test
    void aNestedClassIsNamedWithOrWithoutItsOuterClass() {
        for (String name : List.of("Nested$Box.bump", "Box.bump")) {
            for (Script.Condition c : List.of(Script.at(name), Script.in(name), Script.calls(name), Script.under(name))) {
                Script script = new Script().runUntil("t", c).runToEnd("t");
                assertEquals("x 1", finished(Scenario.of(examples.Nested.class, "main"), script), c + ": " + script.log());
            }
        }
        Script elsewhere = new Script().runUntil("t", Script.under("Other.bump")).runToEnd("t");
        Scenario.of(examples.Nested.class, "main").run(elsewhere);
        assertThrows(AssertionError.class, elsewhere::assertFinished);
    }

    /**
     * A thread that only adds waits in nothing. How determino holds the real thread at a step was on the stack that a
     * condition looks at, LockSupport's park now and then, by the machine's timing.
     */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void howAThreadIsHeldIsNoFrameOfTheProgram() {
        java.util.function.Predicate<nz.rd.determino.run.Choice.View> parked = Script.under("LockSupport.park").or(Script.under("LockSupport.unpark"));
        Script.Condition adding = Script.under("RacyCounter.lambda$main$0");
        int[] seen = new int[2];
        nz.rd.determino.run.Oracle usual = nz.rd.determino.run.Oracle.usual();
        for (int run = 0; run < 30; run++) { // By timing: about once a run.
            Scenario.main(examples.RacyCounter.class).run(new nz.rd.determino.run.Oracle() {
                @Override
                public int next(nz.rd.determino.run.Choice.Next choice) {
                    for (nz.rd.determino.run.Choice.View v : choice.enabled()) {
                        seen[0] += parked.test(v) ? 1 : 0;
                        seen[1] += adding.test(v) ? 1 : 0;
                    }
                    return usual.next(choice);
                }

                @Override
                public int resolve(nz.rd.determino.run.Choice.Resolve choice) {
                    return usual.resolve(choice);
                }
            });
        }
        assertEquals(0, seen[0]);
        assertTrue(seen[1] > 100, seen[1] + "");
    }
}
