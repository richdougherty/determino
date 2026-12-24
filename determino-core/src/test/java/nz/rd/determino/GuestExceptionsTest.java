package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import nz.rd.determino.run.Thrown;
import org.junit.jupiter.api.Test;

/**
 * What a program's threads throw reaches the outcome as a copy, with the program's frames: what ended the run
 * ({@code THREW}), and what killed a thread while the run went on, as a JVM's would.
 */
class GuestExceptionsTest {
    private static String stack(Throwable t) {
        java.io.StringWriter w = new java.io.StringWriter();
        t.printStackTrace(new java.io.PrintWriter(w));
        return w.toString();
    }

    /** Only the program's frames, under the names it knows, and the line each was at. */
    private static void programFramesOnly(Thrown t) {
        for (StackTraceElement f : t.getStackTrace()) {
            assertFalse(f.getClassName().startsWith("nz.rd.determino.") || f.getClassName().startsWith("determino.surrogate.")
                    || f.getMethodName().startsWith("$determino$") || f.getClassName().startsWith("jdk.internal.reflect."), stack(t));
        }
    }

    private static StackTraceElement frame(Thrown t, String className, String method) {
        return Arrays.stream(t.getStackTrace()).filter(f -> f.getClassName().equals(className) && f.getMethodName().startsWith(method))
                .findFirst().orElseThrow(() -> new AssertionError(className + "." + method + " not in\n" + stack(t)));
    }

    @Test
    void anUncaughtExceptionOnAWorkerIsKeptAndTheRunFinishes() {
        Outcome o = Scenario.of(examples.Uncaught.class, "main", (Object) new String[0]).run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        assertEquals(List.of("Exception in thread \"Thread-0\" java.lang.IllegalStateException: boom", "main carries on"), o.output());
        assertNull(o.thrown());
        assertEquals(1, o.uncaught().size());
        Thrown t = o.uncaught().get(0);
        assertEquals("Thread-0", t.thread());
        assertEquals("java.lang.IllegalStateException: boom", t.toString());
        assertTrue(frame(t, "examples.Uncaught", "lambda$main").getLineNumber() > 0, stack(t));
        programFramesOnly(t);
        assertFalse(o.clean());
    }

    @Test
    void anExceptionAHandlerTookIsNotUncaught() {
        Outcome o = Scenario.of(examples.Uncaught.class, "handlers").run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        // a's own handler and b's default handler took theirs; nothing took c's, and the group printed it.
        assertEquals(List.of("c"), o.uncaught().stream().map(Thrown::thread).toList());
        assertEquals("java.lang.IllegalStateException: boom-c", o.uncaught().get(0).toString());
    }

    @Test
    void aHandlerSetThroughSuperTakesTheException() {
        // ForkJoinWorkerThread sets its pool's handler with super.setUncaughtExceptionHandler (invokespecial).
        Outcome o = Scenario.of(examples.Uncaught.class, "superHandler").run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        assertEquals(List.of(), o.uncaught());
        assertEquals(List.of("own: own boom; handler set: true"), o.output());
    }

    @Test
    void aForkJoinPoolsHandlerTakesAWorkersException() {
        Outcome o = Scenario.of(examples.Uncaught.class, "poolHandler").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        assertEquals(List.of(), o.uncaught());
        assertEquals(List.of("handler took it: true"), o.output());
    }

    @Test
    void whatMainThrewIsCopiedWithItsCauseAndLines() {
        Outcome o = Scenario.of(examples.Throws.class, "main", (Object) new String[0]).run(Oracle.usual());
        assertEquals(Outcome.Kind.THREW, o.kind(), o.label());
        Thrown t = o.thrown();
        assertEquals("examples.Throws$Failed", t.className());
        assertEquals("checked 0", t.getMessage());
        assertEquals("main", t.thread());
        assertTrue(frame(t, "examples.Throws", "check").getLineNumber() > 0, stack(t));
        assertTrue(frame(t, "examples.Throws", "main").getLineNumber() > 0, stack(t));
        programFramesOnly(t);
        Thrown cause = (Thrown) t.getCause();
        assertEquals("java.lang.NumberFormatException: For input string: \"not a number\"", cause.toString());
        frame(cause, "java.lang.Integer", "parseInt");
        programFramesOnly(cause);
        assertTrue(o.uncaught().isEmpty());
    }

    @Test
    void aSearchKeepsEachOutcomesUncaughtExceptions() {
        SearchResult r = Scenario.of(examples.Uncaught.class, "main", (Object) new String[0]).explore(1, Reduction.NEEDED_DEPARTURES);
        assertFalse(r.outcomes().isEmpty());
        for (Outcome o : r.outcomes().values()) {
            assertEquals(1, o.uncaught().size(), o.label());
        }
        assertFalse(r.clean());
    }
}
