package nz.rd.determino.trace;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * A recorded sequence of {@link TraceEvent}s, from a sandboxed run ({@code Recording.trace()}) or a
 * {@link FlightRecorder} snapshot, with what you need to read it and to check it.
 *
 * <pre>{@code
 * Trace t = recording.trace();
 * t.matching("conn#2").dump(Path.of("conn2.log"));        // one object's history
 * t.assertNever(e -> e.message().startsWith("double release"), "a double release");
 * t.assertNotAfter(e -> e.message().startsWith("released "),   // nothing may close a connection
 *         (released, e) -> e.message().startsWith("close ")    // once it has been released, until
 *                 && e.message().endsWith(released.args().get(0).toString()), // it's acquired again
 *         e -> e.message().startsWith("acquired "),
 *         "a connection closed after it was released");
 * }</pre>
 */
public final class Trace {
    private final List<TraceEvent> events;

    public Trace(List<TraceEvent> events) {
        this.events = List.copyOf(events);
    }

    public static Trace empty() {
        return new Trace(List.of());
    }

    public List<TraceEvent> events() {
        return events;
    }

    public int size() {
        return events.size();
    }

    public boolean isEmpty() {
        return events.isEmpty();
    }

    public Trace filter(Predicate<TraceEvent> keep) {
        return new Trace(events.stream().filter(keep).toList());
    }

    /** The events whose message (or source) contains {@code text}: an object's or a request's history. */
    public Trace matching(String text) {
        return filter(e -> e.message().contains(text) || e.source().contains(text));
    }

    /** The events from {@code source} (a logger name, "note", "probe"). */
    public Trace from(String source) {
        return filter(e -> e.source().equals(source));
    }

    /** The events within {@code before} and {@code after} events of the first one matching {@code at}. */
    public Trace around(Predicate<TraceEvent> at, int before, int after) {
        for (int i = 0; i < events.size(); i++) {
            if (at.test(events.get(i))) {
                return new Trace(events.subList(Math.max(0, i - before), Math.min(events.size(), i + after + 1)));
            }
        }
        return empty();
    }

    public List<String> messages() {
        return events.stream().map(TraceEvent::message).toList();
    }

    /** Each event rendered on its own line(s). */
    public String render() {
        StringBuilder b = new StringBuilder();
        for (TraceEvent e : events) {
            b.append(e.render()).append('\n');
        }
        return b.toString();
    }

    @Override
    public String toString() {
        return render();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Trace t && t.events.equals(events);
    }

    @Override
    public int hashCode() {
        return events.hashCode();
    }

    public Trace dump(Path file) {
        try {
            Files.writeString(file, render());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return this;
    }

    // ---- checks: each returns normally, or throws an AssertionError that shows where ----

    /** No event may match {@code bad}. */
    public void assertNever(Predicate<TraceEvent> bad, String what) {
        for (int i = 0; i < events.size(); i++) {
            if (bad.test(events.get(i))) {
                throw violation(what, i, List.of(i));
            }
        }
    }

    /**
     * After an event matching {@code start}, no later event may be {@code forbidden} (given the
     * start event), until one that {@code ends} it (given the start event) or the trace ends. For
     * "never X to an object after Y to it, until Z to it": key the predicates on the object.
     */
    public void assertNotAfter(
            Predicate<TraceEvent> start,
            BiPredicate<TraceEvent, TraceEvent> forbidden,
            BiPredicate<TraceEvent, TraceEvent> ends,
            String what) {
        for (int i = 0; i < events.size(); i++) {
            TraceEvent s = events.get(i);
            if (!start.test(s)) {
                continue;
            }
            for (int j = i + 1; j < events.size(); j++) {
                TraceEvent e = events.get(j);
                if (ends.test(s, e)) {
                    break;
                }
                if (forbidden.test(s, e)) {
                    throw violation(what, j, List.of(i, j));
                }
            }
        }
    }

    /** {@link #assertNotAfter(Predicate, BiPredicate, BiPredicate, String)} with an end that doesn't depend on the start. */
    public void assertNotAfter(
            Predicate<TraceEvent> start,
            BiPredicate<TraceEvent, TraceEvent> forbidden,
            Predicate<TraceEvent> ends,
            String what) {
        assertNotAfter(start, forbidden, (s, e) -> ends.test(e), what);
    }

    /** Every event matching {@code open} is followed by one that {@code closes} it (given the open event). */
    public void assertEventually(Predicate<TraceEvent> open, BiPredicate<TraceEvent, TraceEvent> closes, String what) {
        outer:
        for (int i = 0; i < events.size(); i++) {
            TraceEvent o = events.get(i);
            if (!open.test(o)) {
                continue;
            }
            for (int j = i + 1; j < events.size(); j++) {
                if (closes.test(o, events.get(j))) {
                    continue outer;
                }
            }
            throw violation(what, i, List.of(i));
        }
    }

    /** Groups events by a key (e.g. the object they're about), keeping order; events with a null key are left out. */
    public java.util.Map<String, Trace> groupBy(Function<TraceEvent, String> key) {
        java.util.Map<String, List<TraceEvent>> m = new java.util.LinkedHashMap<>();
        for (TraceEvent e : events) {
            String k = key.apply(e);
            if (k != null) {
                m.computeIfAbsent(k, x -> new ArrayList<>()).add(e);
            }
        }
        java.util.Map<String, Trace> out = new java.util.LinkedHashMap<>();
        m.forEach((k, v) -> out.put(k, new Trace(v)));
        return out;
    }

    private static TraceEvent withoutStack(TraceEvent e) {
        return e.stack().isEmpty()
                ? e
                : new TraceEvent(
                        e.seq(), e.nanos(), e.choice(), e.thread(), e.source(), e.format(), e.args(), List.of());
    }

    /** The same events without their stacks: for an overview. */
    public Trace withoutStacks() {
        return new Trace(events.stream().map(Trace::withoutStack).toList());
    }

    private AssertionError violation(String what, int at, List<Integer> marked) {
        StringBuilder b = new StringBuilder("trace check failed: ").append(what).append('\n');
        int from = Math.max(0, at - 15);
        // the first marked event, if it was before the window
        if (!marked.isEmpty() && marked.get(0) < from) {
            b.append("where it started:\n>> ")
                    .append(events.get(marked.get(0)).render())
                    .append("\n...\n");
        }
        for (int i = from; i < Math.min(events.size(), at + 3); i++) {
            TraceEvent e = events.get(i);
            // stacks only for the marked events: the rest are context
            b.append(
                            marked.contains(i)
                                    ? ">> " + e.render()
                                    : "   " + withoutStack(e).render())
                    .append('\n');
        }
        return new AssertionError(b.toString());
    }
}
