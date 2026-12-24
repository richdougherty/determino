package nz.rd.determino;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.trace.Trace;
import nz.rd.determino.trace.TraceEvent;

/**
 * What a recording scenario's run recorded ({@link Sandbox#recording}), as a {@link Trace}: its notes
 * ({@code Guest.note}, {@code noteFrom}, {@code noteStack}, {@code noteThreads}), probe hits ({@link Sandbox#probe})
 * and, if asked for, its {@code java.util.logging} records ({@link Sandbox#recordLogs}). Each event has the virtual
 * time and the number of choices made before it. A run starts it afresh: it holds the latest run's, so give one
 * run at a time a recording of its own.
 *
 * <pre>{@code
 * Recording rec = new Recording();
 * Outcome replay = scenario.probe("pkg.Conn#close").recording(rec).replay(failed.schedule());
 * rec.trace().matching("Conn#2").dump(Path.of("conn2.log"));
 * }</pre>
 */
public final class Recording {
    private final List<TraceEvent> events = new ArrayList<>();

    synchronized void start() {
        events.clear();
    }

    synchronized void add(
            long nanos, long choice, String thread, String source, String format, Object[] args, List<String> stack) {
        events.add(new TraceEvent(
                events.size(),
                nanos,
                choice,
                thread,
                source,
                format,
                args == null ? null : java.util.Arrays.asList(args),
                stack));
    }

    /** What the latest run recorded, so far: the whole run's once it has ended. */
    public synchronized Trace trace() {
        return new Trace(List.copyOf(events));
    }
}
