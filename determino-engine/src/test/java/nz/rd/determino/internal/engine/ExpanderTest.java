package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Spins;
import org.junit.jupiter.api.Test;

/** Which runs a run exposes, from records written by hand: no program runs. */
class ExpanderTest {
    private static final Op READ_X = Op.use("read", "x"), WRITE_X = Op.change("write", "x"), WRITE_Y = Op.change("write", "y");
    private static final Op LOCAL = Op.local("compute");

    private static Choice.View thread(String id, Op op) {
        return new AgentView(id, id, Engine.Rank.THREAD, op, false, null, () -> new StackTraceElement[0]);
    }

    private static Choice.View clock() {
        return new AgentView("clock", "clock", Engine.Rank.LAZY, Op.change("time passes", Op.TIME), false, null, () -> new StackTraceElement[0]);
    }

    /** A choice at which the usual agent, the first of {@code enabled}, stepped. */
    private static Recorded.Next next(int departuresBefore, long repeat, Choice.View... enabled) {
        return new Recorded.Next(List.of(enabled), Map.of(), 0, departuresBefore, repeat, Set.of(), null, did(AgentView.of(enabled[0]).op()));
    }

    private static Recorded.Did did(Op op) {
        Recorded.Did did = new Recorded.Did(op);
        did.taken();
        return did;
    }

    private static Recorded run(List<Object> prefix, Recorded.Node... nodes) {
        Recorded r = new Recorded(prefix, List.of());
        r.nodes.addAll(List.of(nodes));
        return r;
    }

    private static Expander.Exposed expose(int bound, Reduction reduction, Spins spins, Recorded run) {
        return new Expander(bound, reduction, spins, false, false).expose(run, null, 1_000);
    }

    private static List<List<Object>> prefixes(Expander.Exposed e) {
        return e.children().stream().map(Explorer.Child::prefix).toList();
    }

    /** Each other agent at each choice, after the choices the run made before it. */
    @Test
    void aRunExposesEachOtherChoiceItCouldHaveMade() {
        Recorded r = run(
                List.of("b"),
                next(1, 1, thread("a", READ_X), thread("b", WRITE_X)),
                new Recorded.Resolve(3, Map.of(), 1, null),
                next(1, 1, thread("a", WRITE_X), thread("b", WRITE_X), thread("c", WRITE_Y)));
        Expander.Exposed e = expose(5, Reduction.NONE, Spins.EVERY, r);
        assertEquals(
                List.of(List.of("b", "b"), List.of("b", "a", 1), List.of("b", "a", 2), List.of("b", "a", 0, "b"), List.of("b", "a", 0, "c")),
                prefixes(e));
        assertTrue(e.children().stream().allMatch(c -> c.departures() == 2), "each is one departure more");
    }

    @Test
    void aRunAtTheBoundExposesNone() {
        Recorded r = run(List.of("b"), next(1, 1, thread("a", READ_X), thread("b", WRITE_X)), new Recorded.Resolve(3, Map.of(), 1, null));
        assertEquals(List.of(), prefixes(expose(1, Reduction.NONE, Spins.EVERY, r)));
    }

    /** Nothing can race with a usual step that touches nothing shared, so going before it is needless; only time may matter. */
    @Test
    void neededDeparturesDoesNotGoBeforeALocalStep() {
        Recorded r = run(List.of(), next(0, 1, thread("a", LOCAL), thread("b", WRITE_X)));
        assertEquals(List.of(), prefixes(expose(1, Reduction.NEEDED_DEPARTURES, Spins.EVERY, r)));
        assertEquals(List.of(List.of("b")), prefixes(expose(1, Reduction.NONE, Spins.EVERY, r)));
        // Time passing first can differ, if a's step is all there is to do; not if b could go on without it.
        Recorded alone = run(List.of(), next(0, 1, thread("a", LOCAL), clock()));
        assertEquals(List.of(List.of("clock")), prefixes(expose(1, Reduction.NEEDED_DEPARTURES, Spins.EVERY, alone)));
        Recorded busy = run(List.of(), next(0, 1, thread("a", LOCAL), thread("b", WRITE_X), clock()));
        assertEquals(List.of(), prefixes(expose(1, Reduction.NEEDED_DEPARTURES, Spins.EVERY, busy)));
    }

    /** What was tried from a point before sleeps in the runs tried after, unless the new first step conflicts with it. */
    @Test
    void sleepSetsPutToSleepWhatWasTriedAndDoesNotConflict() {
        Recorded r = run(List.of(), next(0, 1, thread("a", READ_X), thread("b", WRITE_Y), thread("c", WRITE_X)));
        List<Explorer.Child> children = expose(Integer.MAX_VALUE, Reduction.SLEEP_SETS, Spins.EVERY, r).children();
        assertEquals(List.of("b", "c"), children.stream().map(Explorer.Child::alt).toList());
        assertEquals(Set.of("a"), children.get(0).sleep().keySet());
        assertEquals(Set.of("b"), children.get(1).sleep().keySet(), "a's read races with c's write, so it stays awake");
    }

    @Test
    void anAgentAsleepIsNotTried() {
        Recorded r = run(List.of(), new Recorded.Next(
                List.of(thread("a", READ_X), thread("b", WRITE_Y), thread("c", WRITE_X)), Map.of("b", WRITE_Y), 0, 0, 1, Set.of(), null, did(READ_X)));
        assertEquals(List.of(List.of("c")), prefixes(expose(Integer.MAX_VALUE, Reduction.SLEEP_SETS, Spins.EVERY, r)));
    }

    /** Of a loop's nine rounds: the 1st, 2nd, 3rd, 5th and 8th, and the last; the rest are counted. */
    @Test
    void aLoopsRepeatsAreSampledAndItsLastIsTried() {
        Recorded.Node[] rounds = new Recorded.Node[9];
        for (int i = 0; i < rounds.length; i++) {
            rounds[i] = next(0, i + 1, thread("a", READ_X), thread("b", WRITE_X));
        }
        Expander.Exposed e = expose(1, Reduction.NEEDED_DEPARTURES, Spins.FIBONACCI, run(List.of(), rounds));
        assertEquals(List.of(1, 2, 3, 5, 8, 9), prefixes(e).stream().map(List::size).toList());
        assertEquals(3, e.spinsSkipped());
        assertEquals(9, expose(1, Reduction.NEEDED_DEPARTURES, Spins.EVERY, run(List.of(), rounds)).children().size());
    }

    /** A step passed over that nothing has raced with yet: an agent that takes it now ends its run as pruned, and is marked so. */
    @Test
    void aRunThatWouldBePrunedAtOnceIsMarked() {
        Recorded r = run(List.of("b"), new Recorded.Next(
                List.of(thread("c", READ_X), thread("a", WRITE_Y), thread("d", WRITE_X)), Map.of(), 0, 1, 1, Set.of("a"), null, did(READ_X)));
        List<Explorer.Child> children = expose(2, Reduction.NEEDED_DEPARTURES, Spins.EVERY, r).children();
        assertEquals(List.of("a", "d"), children.stream().map(Explorer.Child::alt).toList());
        assertTrue(children.get(0).atOnce());
        assertFalse(children.get(1).atOnce());
    }

    private static Recorded aLocalStepThatDid(Recorded.Did did) {
        return run(List.of(), new Recorded.Next(
                List.of(thread("a", LOCAL), thread("b", WRITE_X)), Map.of(), 0, 0, 1, Set.of(), null, did));
    }

    /** What a step's thread touched after it, with no step, may race, though the step touches nothing: the run without it is told of that. */
    @Test
    void whatFollowsAStepUnseenCountsAsPartOfIt() {
        Recorded.Did did = did(LOCAL);
        assertEquals(0, expose(1, Reduction.NEEDED_DEPARTURES, Spins.EVERY, aLocalStepThatDid(did)).children().size());
        did.unseen(READ_X);
        List<Explorer.Child> children = expose(1, Reduction.NEEDED_DEPARTURES, Spins.EVERY, aLocalStepThatDid(did)).children();
        assertEquals(List.of("b"), children.stream().map(Explorer.Child::alt).toList());
        assertTrue(children.get(0).passed().get(0).conflicts(WRITE_X));
        assertFalse(children.get(0).passed().get(0).conflicts(WRITE_Y));
    }

    /** A step the run ended before may do anything, unless it was passed over before and the run was pruned at it. */
    @Test
    void aStepNeverTakenMayDoAnything() {
        Recorded.Did never = new Recorded.Did(LOCAL), pruned = new Recorded.Did(LOCAL);
        assertTrue(never.op().conflicts(READ_X));
        pruned.as(READ_X);
        assertFalse(pruned.op().conflicts(READ_X));
        assertTrue(pruned.op().conflicts(WRITE_X));
    }

    /** Each thing touched is added to a copy of the rest, so a step after which very much is touched counts as touching anything. */
    @Test
    void aStepThatTouchesVeryMuchIsKeptShort() {
        Recorded.Did did = did(LOCAL);
        for (int i = 0; i < 10_000; i++) {
            did.unseen(Op.use("read", "field " + i));
        }
        assertTrue(did.op().touchCount() < 100, () -> did.op().touchCount() + " touches");
        assertTrue(did.op().conflicts(Op.change("write", "field 9999")));
    }

    /** A step that does more when it takes another way: the runs made in its place are made again, going by that too. */
    @Test
    void aStepThatDoesMoreAnotherWayIsDepartedFromAgain() {
        Recorded.Did did = did(READ_X);
        Recorded first = run(
                List.of(),
                new Recorded.Next(List.of(thread("a", READ_X), thread("b", WRITE_Y)), Map.of(), 0, 0, 1, Set.of(), null, did),
                new Recorded.Resolve(2, Map.of(), 0, did));
        List<Explorer.Child> children = expose(2, Reduction.NEEDED_DEPARTURES, Spins.EVERY, first).children();
        assertEquals(List.of("b", 1), children.stream().map(Explorer.Child::alt).toList());
        assertFalse(children.get(0).passed().get(0).conflicts(WRITE_Y));

        Recorded second = new Recorded(children.get(1).prefix(), List.of());
        second.another = did(LOCAL);
        second.another.unseen(READ_X);
        assertEquals(List.of(), another(2, second, children.get(1)));
        second.another.unseen(Op.use("read", "y"));
        List<Explorer.Child> again = another(2, second, children.get(1));
        assertEquals(List.of(List.of("b")), again.stream().map(Explorer.Child::prefix).toList());
        assertTrue(again.get(0).passed().get(0).conflicts(WRITE_Y));
        assertEquals(List.of(), another(1, second, children.get(1))); // One for b, and none left for the other way.
    }

    private static List<Explorer.Child> another(int bound, Recorded run, Explorer.Child at) {
        return new Expander(bound, Reduction.NEEDED_DEPARTURES, Spins.EVERY, false, false).expose(run, at.way(), 1_000).children();
    }
}
