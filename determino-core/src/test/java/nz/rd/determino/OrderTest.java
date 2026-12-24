package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * An order between events as a guard on steps, not a way of choosing them: it goes with the usual run, with a random
 * one and with a search, and one that can't be met is a deadlock that says which event can't come.
 */
class OrderTest {
    private static Scenario counter() {
        return Scenario.main(examples.RacyCounter.class);
    }

    private static final Script.Condition READ = Script.about("read").and(Script.on("RacyCounter.count"));
    private static final Script.Condition WRITE = Script.about("write").and(Script.on("RacyCounter.count"));

    /** The second thread's first read comes before the first thread's first write: one update is lost at least. */
    private static final Order LOST = Order.of().event("b reads", "t.1", READ).event("a writes", "t.0", WRITE).before("b reads", "a writes");

    @Test
    void theUsualRunUnderAnOrderIsTheRunTheOrderAsksFor() {
        assertEquals("200", counter().run(Oracle.usual()).label());
        Outcome o = counter().holding(LOST).run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        assertNotEquals("200", o.label());
        // Nobody chose anything: the first thread was held, as if it waited for a lock, and the others went on as usual.
        assertEquals(0, o.schedule().departures().size(), o.schedule().toString());
    }

    /** The order is the scenario's, so a schedule found under it replays under it, and a search may be configured. */
    @Test
    void aScheduleFoundUnderAnOrderReplaysUnderIt() {
        Scenario held = counter().holding(LOST);
        SearchResult found = held.search().bound(1).run();
        assertTrue(found.outcomes().size() > 1, found.outcomes().keySet().toString());
        found.schedules().forEach((label, schedule) -> assertEquals(label, held.replay(schedule).label()));
        // Without the order the scenario is as it was.
        assertEquals("200", held.holding(null).run(Oracle.usual()).label());
    }

    @Test
    void anOrderGoesWithAnyOracleAndWithASearch() {
        for (long seed = 0; seed < 10; seed++) {
            Outcome o = counter().holding(LOST).run(Oracle.random(seed, 0.3));
            assertEquals(Outcome.Kind.FINISHED, o.kind(), "seed " + seed + ": " + o.label());
        }
        // Every run within a departure that satisfies it, reduced and not: the same outcomes. The full count is among
        // them (the second thread may run to its end before the first has read anything: the order asks for no
        // overlap), and so is the usual run under the order, which loses all of one thread's updates.
        SearchResult reduced = counter().holding(LOST).explore(1, Reduction.NEEDED_DEPARTURES);
        SearchResult plain = counter().holding(LOST).explore(1, Reduction.NONE);
        assertEquals(plain.outcomes().keySet(), reduced.outcomes().keySet());
        assertTrue(reduced.outcomes().containsKey("100") && reduced.outcomes().containsKey("200"), reduced.outcomes().keySet().toString());
        assertTrue(reduced.runs() <= plain.runs(), reduced.runs() + " of " + plain.runs());
    }

    @Test
    void anOrderThatCannotBeMetIsADeadlockThatNamesTheEvent() {
        Order circular = Order.of().event("b reads", "t.1", READ).event("a writes", "t.0", WRITE)
                .before("b reads", "a writes").before("a writes", "b reads");
        Outcome o = counter().holding(circular).run(Oracle.usual());
        assertEquals(Outcome.Kind.DEADLOCK, o.kind(), o.label());
        assertTrue(o.detail().contains("is held before it can") && o.detail().contains("\"a writes\" waits for \"b reads\""), o.detail());
    }

    @Test
    void aSchedulesDeparturesBecomeAnOrderThatMakesTheSameKindOfRun() {
        // A search finds the lost update as a schedule: who went before whom at two choices of one run. The witness
        // says what those departures were for: which step had to come before which. Run under that order, with
        // nobody choosing anything, the count is short again.
        SearchResult found = counter().explore(2, Reduction.NEEDED_DEPARTURES, 5_000);
        String lost = found.outcomes().keySet().stream().filter(o -> !o.equals("200")).findFirst().orElseThrow();
        Order witness = Order.explaining(counter(), found.schedules().get(lost));
        String text = witness.toString();
        assertTrue(text.contains("RacyCounter.count") && text.contains("not before"), text);
        Outcome under = counter().holding(witness).run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, under.kind(), under.label() + "\n" + text);
        assertNotEquals("200", under.label(), text);
        assertEquals(0, under.schedule().departures().size());
        // Sufficient, by search: every run within a departure in which the order holds loses an update. That is the
        // difference between a schedule (one run) and what it was a witness of.
        SearchResult all = counter().holding(witness).explore(1, Reduction.NEEDED_DEPARTURES);
        assertTrue(all.runs() > 1 && !all.outcomes().containsKey("200"), all.runs() + " runs: " + all.outcomes().keySet());
        // And the usual schedule has no departures, so nothing to witness: the empty order, the usual run.
        assertEquals("", Order.explaining(counter(), counter().run(Oracle.usual()).schedule()).toString());
    }

    /** The run is made again as it was, a store buffer that a script held included: it was once made without, and explained nothing. */
    @Test
    @Tag("reproducer")
    void aScheduleWithAHeldStoreIsExplained() {
        Scenario sb = Scenario.of(examples.StoreBufferingAfterWork.class, "run", 20)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(MemoryModel.X86_64);
        Schedule s = sb.run(new Script()
                        .holdStores("T1")
                        .runUntil("T1", Script.about("store reaches memory"))
                        .runToEnd("T2")
                        .runToEnd("T1"))
                .schedule();
        assertTrue(!s.holds().isEmpty(), s.toString());
        String text = Order.explaining(sb, s).toString();
        assertTrue(text.contains("not before T2 read StoreBufferingAfterWork.x"), text);
    }

    /** A schedule of another program explains nothing here, and is refused, not taken for one with no order. */
    @Test
    @Tag("reproducer")
    void aScheduleThatDoesNotFitIsNotExplained() {
        Schedule s = Schedule.parse("determino schedule 1\nt#1 -> t.7\n");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Order.explaining(counter(), s));
        assertTrue(e.getMessage().contains("doesn't fit"), e.getMessage());
    }

    /** A condition an order can't ask was once never met, so the order asked for nothing, without a word. */
    @Test
    @Tag("reproducer")
    void anOrdersConditionOnTheStackIsRefused() {
        for (Script.Condition stack : java.util.List.of(
                Script.in("RacyCounter.add"), Script.under("RacyCounter.add"), Script.calls("RacyCounter.add"))) {
            Order order = Order.of().event("b reads", "t.1", READ).event("a writes", "t.0", WRITE.and(stack)).before("b reads", "a writes");
            String refused = assertThrows(IllegalArgumentException.class, () -> counter().holding(order).run(Oracle.usual()))
                    .getMessage();
            assertTrue(refused.startsWith("event a writes: an order's condition is about the step itself"), refused);
        }
    }

    @Test
    @Tag("reproducer")
    void anEventThatCannotBeOrIsGivenTwiceIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> Order.of().event("e", "t.0", READ, 0));
        assertThrows(IllegalArgumentException.class, () -> Order.of().event("e", "t.0", READ).event("e", "t.1", READ));
    }

    /** A scenario is immutable: an order added to later, as it is built in place, doesn't change one that holds it. */
    @Test
    @Tag("reproducer")
    void aScenarioKeepsTheOrderAsItWasGiven() {
        Order order = Order.of().event("b reads", "t.1", READ).event("a writes", "t.0", WRITE);
        Scenario held = counter().holding(order);
        order.before("b reads", "a writes");
        assertEquals("200", held.run(Oracle.usual()).label());
        assertNotEquals("200", counter().holding(order).run(Oracle.usual()).label());
    }
}
