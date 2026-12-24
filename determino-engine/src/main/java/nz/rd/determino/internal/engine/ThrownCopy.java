package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import nz.rd.determino.run.Thrown;

/** Makes a {@link Thrown} of what a thread of a run threw. */
final class ThrownCopy {
    private ThrownCopy() {}

    /**
     * A copy of {@code t}, thrown on {@code thread}. Made on the thread that caught it, while the run goes on: the
     * original's own {@code getMessage} and {@code getCause} may be the program's code. If they throw, what they
     * would have said is replaced by what can be said without them.
     */
    static Thrown of(Throwable t, String thread, Engine.Frames frames) {
        return copy(t, thread, frames, new IdentityHashMap<>());
    }

    private static Thrown copy(Throwable t, String thread, Engine.Frames frames, Map<Throwable, Thrown> seen) {
        Thrown done = seen.get(t);
        if (done != null) {
            return done; // A cycle of causes: the JDK prints it as one, and so does the copy.
        }
        String message;
        try {
            message = t.getMessage();
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            message = "(its getMessage threw " + e.getClass().getName() + ")";
        }
        Thrown copy = Making.it().thrown(frames.name(t.getClass().getName()), message, thread);
        seen.put(t, copy);
        StackTraceElement[] stack;
        try {
            stack = program(t.getStackTrace(), frames);
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            stack = new StackTraceElement[0];
        }
        copy.setStackTrace(stack);
        try {
            Throwable cause = t.getCause();
            if (cause != null && cause != t) {
                copy.initCause(copy(cause, thread, frames, seen));
            }
            for (Throwable s : t.getSuppressed()) {
                copy.addSuppressed(copy(s, thread, frames, seen));
            }
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            // Causes the program's own code wouldn't give: the copy has what it got before that.
        }
        return copy;
    }

    /**
     * A stack as the program would see it on a JVM of its own: what is below the engine's thread (its carrier's own
     * frames) and the engine's and the layer's frames in between are taken out.
     */
    static StackTraceElement[] program(StackTraceElement[] raw, Engine.Frames frames) {
        int end = raw.length;
        for (int i = raw.length - 1; i >= 0; i--) {
            if (raw[i].getClassName().equals(CARRIER)) {
                end = i; // The outermost frame of the engine's thread: below it, the carrier's own.
                break;
            }
        }
        List<StackTraceElement> out = new ArrayList<>();
        for (int i = 0; i < end; i++) {
            StackTraceElement f = raw[i];
            if (frames.ours(f) || frames.hidden(f)) {
                continue;
            }
            // Without the class loader's name: the program's classes are loaded by the run's loaders, where a JVM of
            // its own would load them with its application loader, whose name a stack doesn't show.
            out.add(new StackTraceElement(
                    null,
                    f.getModuleName(),
                    f.getModuleVersion(),
                    frames.name(f.getClassName()),
                    frames.method(f.getMethodName()),
                    f.getFileName(),
                    f.getLineNumber()));
        }
        return out.toArray(new StackTraceElement[0]);
    }

    /** The class whose method a run's thread runs in on its carrier. */
    private static final String CARRIER = ProgramThread.class.getName();
}
