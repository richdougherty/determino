package nz.rd.determino.trace;

import java.util.List;

/**
 * One event in a trace: a note, a captured log line, or a probe hit. The same shape inside the
 * sandbox (where {@code nanos} is virtual time and {@code choice} the number of the
 * run's choices made before it) and on a real JVM through {@link FlightRecorder} ({@code nanos} since
 * the recorder started, {@code choice} -1).
 *
 * <p>The message is {@code format} with each {@code {}} replaced by the next argument, rendered
 * only when asked for. Inside the sandbox the arguments are already safe to render on any thread:
 * strings, numbers, booleans, characters, enum names, class names, or a stable per-run name
 * ({@code SimpleName#3}) for any other object.
 *
 * @param seq       position in the trace, from 0
 * @param nanos     when: virtual nanoseconds in the sandbox, nanoseconds since the recorder started outside
 * @param choice    the run's choices made before this event (sandbox), or -1
 * @param thread    the thread that recorded it
 * @param source    who: a logger name, "note", "probe", or the caller's own label
 * @param stack     the recording thread's stack (probes, or when asked for), innermost first; empty if none
 */
public record TraceEvent(
        long seq,
        long nanos,
        long choice,
        String thread,
        String source,
        String format,
        List<Object> args,
        List<String> stack) {
    public TraceEvent {
        args = args == null // They may be null themselves, which List.copyOf refuses.
                ? List.of()
                : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(args));
        stack = stack == null ? List.of() : List.copyOf(stack);
    }

    /** The format with its arguments filled in. */
    public String message() {
        if (args.isEmpty()) {
            return format;
        }
        StringBuilder b = new StringBuilder();
        int a = 0;
        for (int i = 0; i < format.length(); ) {
            if (a < args.size() && format.startsWith("{}", i)) {
                b.append(args.get(a++));
                i += 2;
            } else {
                b.append(format.charAt(i++));
            }
        }
        return b.toString();
    }

    /** One line: time, thread, source and message (and the stack, indented, if any). */
    public String render() {
        StringBuilder b = new StringBuilder(String.format(
                "%12.3f ms %s%-20s %-16s %s",
                nanos / 1e6, choice >= 0 ? String.format("#%-7d ", choice) : "", thread, source, message()));
        for (String frame : stack) {
            b.append("\n        at ").append(frame);
        }
        return b.toString();
    }

    @Override
    public String toString() {
        return render();
    }
}
