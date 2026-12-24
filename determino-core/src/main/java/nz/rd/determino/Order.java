package nz.rd.determino;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.internal.engine.AgentView;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Reduction;

/**
 * An order between events of a run, and nothing else about it: <em>this step doesn't happen before that one has</em>.
 *
 * <pre>{@code
 * Order lostUpdate = Order.of()
 *     .event("b reads", "t.1", Script.about("read").and(Script.on("RacyCounter.count")))
 *     .event("a writes", "t.0", Script.about("write").and(Script.on("RacyCounter.count")))
 *     .before("b reads", "a writes");
 * Scenario held = scenario.holding(lostUpdate);
 * held.run(Oracle.usual());                                  // everything else as usual
 * held.explore(2, Reduction.NEEDED_DEPARTURES);     // every run within 2 departures that satisfies it
 * }</pre>
 *
 * An event is the first step a thread takes that a condition holds for (a {@link Script.Condition} on the step
 * itself: {@code at}, {@code about}, {@code on}; one that walks the stack, as {@code in}, {@code under} and {@code calls} do,
 * is refused when a run asks it). A thread about to take a step
 * that is an event whose predecessors haven't all happened is <em>held</em>: it can't step, as if it were waiting
 * for a lock. So, unlike a {@link Script}, an order isn't a way of choosing: it goes with any oracle, and with a
 * search. An order that can't be satisfied shows as a deadlock that names the event that can't come.
 *
 * <p>Built in place: {@link #event} and {@link #before} add to this order and return it, so two orders need two
 * {@link #of()}s. Each run gets its own state from {@link #start}, so one order serves any number of runs.
 */
public final class Order {
    private record Event(String name, String thread, Script.Condition condition, int occurrence, Object marker) {}

    private final Map<String, Event> events = new LinkedHashMap<>();
    private final Map<String, List<String>> predecessors = new LinkedHashMap<>();

    private Order() {}

    /**
     * What {@code schedule}'s departures were <em>for</em>, as an {@link Order}: for each departure, the step that was made
     * to wait and the step that raced with it while it waited, with the edge "the one that raced, before the one that
     * waited". The schedule says who went before whom at particular choices of one run; the order says which steps
     * have to come before which, and nothing else, so it holds for any run that has those steps: under the usual oracle,
     * a random one, or a search.
     *
     * <p>And one thing more, which is what most races are: if, while a step waited, something conflicted with the
     * step its thread took <em>before</em> it (it read, was made to wait, and what it read was overwritten), that is
     * an order too: the earlier step, then the one that conflicted, then the one that waited. A lost update is exactly
     * that, and without it the order is not sufficient: a search under it still finds runs that don't fail.
     *
     * <p>An event is named by its thread, what the step does to what, and which such step of that thread it is. Only
     * departures of who steps next give edges; how a step turned out (a stale read, an injected fault) is not an order.
     *
     * @throws IllegalArgumentException if {@code schedule} doesn't fit {@code scenario}
     */
    public static Order explaining(Scenario scenario, nz.rd.determino.run.Schedule schedule) {
        return Witness.of(scenario, schedule);
    }

    public static Order of() {
        return new Order();
    }

    /** The first step of {@code thread} (by name) that {@code condition} holds for. */
    public Order event(String name, String thread, Script.Condition condition) {
        return event(name, thread, condition, 1);
    }

    /** The {@code occurrence}th step of {@code thread} that {@code condition} holds for. */
    public Order event(String name, String thread, Script.Condition condition, int occurrence) {
        java.util.Objects.requireNonNull(name, "event: a name for the event");
        java.util.Objects.requireNonNull(thread, "event: the thread's name");
        java.util.Objects.requireNonNull(condition, "event: the condition its step meets");
        if (occurrence < 1) {
            throw new IllegalArgumentException("event " + name + ": occurrence " + occurrence + " (the first is 1)");
        }
        Event given = events.get(name);
        if (given != null) {
            if (given.thread().equals(thread)
                    && given.occurrence() == occurrence
                    && given.condition().toString().equals(condition.toString())) {
                return this; // The same event again.
            }
            throw new IllegalArgumentException("event " + name + " is given twice: each event has a name of its own");
        }
        events.put(name, new Event(name, thread, condition, occurrence, new Op.Unsaid("event " + name)));
        return this;
    }

    /** The events, and for each what it waits for: for a reader. */
    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        for (Event e : events.values()) {
            sb.append(sb.length() == 0 ? "" : "\n")
                    .append(e.name())
                    .append(": ")
                    .append(e.thread())
                    .append(' ')
                    .append(e.condition())
                    .append(e.occurrence() == 1 ? "" : " (occurrence " + e.occurrence() + ")");
            for (String earlier : predecessors.getOrDefault(e.name(), List.of())) {
                sb.append("\n  not before ").append(earlier);
            }
        }
        return sb.toString();
    }

    /** {@code later} doesn't happen until {@code earlier} has. */
    public Order before(String earlier, String later) {
        if (!events.containsKey(earlier) || !events.containsKey(later)) {
            throw new IllegalArgumentException("no such event: " + (events.containsKey(earlier) ? later : earlier));
        }
        predecessors.computeIfAbsent(later, k -> new ArrayList<>()).add(earlier);
        return this;
    }

    /** This order as it is now, for a sandbox to keep: what is added to this one later doesn't change it. */
    Order copy() {
        Order o = new Order();
        o.events.putAll(events);
        predecessors.forEach((later, earlier) -> o.predecessors.put(later, new ArrayList<>(earlier)));
        return o;
    }

    /** One run's state: what has happened so far. */
    Run start() {
        return new Run();
    }

    final class Run implements Engine.Hold, Engine.Listener {
        private final Set<String> happened = new HashSet<>();
        /** How many steps each event's condition has held for so far: the event is its occurrence-th. */
        private final Map<String, Integer> matched = new java.util.HashMap<>();

        /** The event this step would be, if it is one that hasn't happened. */
        private Event eventOf(String thread, Op op) {
            Choice.View step = null;
            for (Event e : events.values()) {
                if (e.thread().equals(thread)
                        && !happened.contains(e.name())
                        && matched.getOrDefault(e.name(), 0) == e.occurrence() - 1) {
                    if (step == null) {
                        step = new AgentView(thread, thread, Engine.Rank.THREAD, op, false, null, () -> {
                            throw new IllegalArgumentException("event " + e.name() + ": an order's condition is"
                                    + " about the step itself (at, about, on), not the stack (" + e.condition() + ")");
                        });
                    }
                    if (e.condition().test(step)) {
                        return e;
                    }
                }
            }
            return null;
        }

        @Override
        public String held(String thread, Op op) {
            Event e = eventOf(thread, op);
            if (e != null) {
                for (String earlier : predecessors.getOrDefault(e.name(), List.of())) {
                    if (!happened.contains(earlier)) {
                        return "\"" + e.name() + "\" waits for \"" + earlier + "\"";
                    }
                }
            }
            return null;
        }

        @Override
        public Op declares(String thread, Op op) {
            Event e = eventOf(thread, op);
            if (e == null) {
                return op;
            }
            // It brings its own event about, which those held for it wait on; and it waits on its predecessors'.
            Op declared = op.changing(e.marker());
            for (String earlier : predecessors.getOrDefault(e.name(), List.of())) {
                declared = declared.using(events.get(earlier).marker());
            }
            return declared;
        }

        @Override
        public void onStep(Choice.View agent) {
            if (agent.isThread()) {
                for (Event e : events.values()) {
                    if (e.thread().equals(agent.name())
                            && !happened.contains(e.name())
                            && e.condition().test(agent)
                            && matched.merge(e.name(), 1, Integer::sum) == e.occurrence()) {
                        happened.add(e.name());
                    }
                }
            }
        }

        /** The events that never came. */
        List<String> missing() {
            List<String> out = new ArrayList<>(events.keySet());
            out.removeAll(happened);
            return out;
        }
    }
}
