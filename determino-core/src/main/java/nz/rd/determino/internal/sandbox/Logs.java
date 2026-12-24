package nz.rd.determino.internal.sandbox;

import nz.rd.determino.Sandbox;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * The program's {@code java.util.logging} records, into its run's recording ({@link Sandbox#recordLogs}).
 * {@code java.util.logging} is the run's own, inside ({@code Program.isLogging}): its {@code Logger.log(LogRecord)}
 * calls here with each record its logger lets through (by the logger's level and filter, the run's), whatever handlers
 * there are. What it hands over is copied as the record is filled in, outside the run's memory, so recording reads
 * nothing of the run's and takes no steps.
 */
public final class Logs {
    private Logs() {}

    /** A record a logger let through, from {@code LogRecord}'s copies of its fields ({@code SiteRewriter}). */
    public static void record(String loggerName, String message, Object[] params, Throwable thrown) {
        Ctx c = Engine.current();
        if (c == null
                || !(c.engine().service(Machine.class) instanceof Machine m)
                || !m.config.recording().logs()
                || !m.recorder.recording()) {
            return;
        }
        // The raw message and its parameters, never formatted here: formatting would run the program's toString.
        String msg = message == null ? "" : message;
        if (params != null && params.length > 0) {
            msg = msg.replaceAll("\\{\\d+}", "{}");
        }
        if (thrown != null) {
            msg = msg + "  [" + thrown.getClass().getName() + "]";
        }
        m.recorder.record(c, loggerName == null ? "jul" : loggerName, msg, params, false);
    }
}
