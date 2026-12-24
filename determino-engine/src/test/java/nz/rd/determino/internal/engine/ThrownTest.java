package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Thrown;
import org.junit.jupiter.api.Test;

/** What a run's threads throw reaches the outcome as a copy, with its stack. */
class ThrownTest {
    private static Outcome run(Body main) {
        return Engine.run(main, new Config(Oracle.usual()));
    }

    private static void fails(Ctx ctx) {
        ctx.step(Op.local("before"));
        throw new IllegalStateException("broken", new java.io.IOException("underneath"));
    }

    @Test
    void threwCarriesACopyWithTheStack() {
        Outcome o = run(ThrownTest::fails);
        assertEquals(Outcome.Kind.THREW, o.kind());
        assertEquals("main: java.lang.IllegalStateException: broken", o.detail());
        Thrown t = o.thrown();
        assertNotNull(t);
        assertEquals("java.lang.IllegalStateException", t.className());
        assertEquals("broken", t.getMessage());
        assertEquals("main", t.thread());
        assertEquals("java.lang.IllegalStateException: broken", t.toString());
        // The thread's code on top, and nothing of the engine's or its carrier's.
        StackTraceElement top = t.getStackTrace()[0];
        assertEquals(ThrownTest.class.getName(), top.getClassName());
        assertEquals("fails", top.getMethodName());
        assertTrue(top.getLineNumber() > 0);
        for (StackTraceElement f : t.getStackTrace()) {
            assertFalse(f.getClassName().startsWith(Engine.class.getName()), Arrays.toString(t.getStackTrace()));
            assertFalse(f.getClassName().equals("java.lang.Thread"), Arrays.toString(t.getStackTrace()));
        }
        Thrown cause = (Thrown) t.getCause();
        assertEquals("java.io.IOException: underneath", cause.toString());
        assertTrue(o.uncaught().isEmpty());
        assertFalse(o.clean());
    }

    @Test
    void aFinishedRunHasNothingThrown() {
        Outcome o = run(ctx -> ctx.emit("hi"));
        assertEquals(Outcome.Kind.FINISHED, o.kind());
        assertNull(o.thrown());
        assertEquals(List.of(), o.uncaught());
        assertTrue(o.clean());
    }

    @Test
    void aCauseCycleIsCopiedOnce() {
        Outcome o = run(ctx -> {
            RuntimeException a = new RuntimeException("a");
            RuntimeException b = new RuntimeException("b", a);
            a.initCause(b);
            throw a;
        });
        Thrown t = o.thrown();
        assertSame(t, t.getCause().getCause());
    }

    /** What a guest class's getMessage throws doesn't stop the copy. */
    @Test
    void aMessageThatThrowsIsSaidSo() {
        Outcome o = run(ctx -> {
            throw new RuntimeException() {
                @Override
                public String getMessage() {
                    throw new UnsupportedOperationException();
                }

                @Override
                public String toString() {
                    return "odd";
                }
            };
        });
        assertEquals(Outcome.Kind.THREW, o.kind());
        assertTrue(o.thrown().getMessage().contains("getMessage threw java.lang.UnsupportedOperationException"), o.thrown().getMessage());
    }

    /** The layer above says a thread died of an exception nothing caught; the run goes on and finishes, saying so. */
    @Test
    void uncaughtExceptionsAreKeptAndTheRunGoesOn() {
        Outcome o = run(ctx -> {
            Ctx worker = ctx.spawn("worker", c -> {
                try {
                    fails(c);
                } catch (IllegalStateException e) {
                    c.engine().uncaught(c.name(), e);
                }
            });
            ctx.await(Op.use("join", "worker"), () -> ctx.ended(worker), Engine.NEVER);
            ctx.emit("main done");
        });
        assertEquals(Outcome.Kind.FINISHED, o.kind());
        assertEquals(List.of("main done"), o.output());
        assertEquals(1, o.uncaught().size());
        Thrown t = o.uncaught().get(0);
        assertEquals("worker", t.thread());
        assertEquals("java.lang.IllegalStateException: broken", t.toString());
        assertEquals("fails", t.getStackTrace()[0].getMethodName());
        assertFalse(o.clean());
    }

    @Test
    void theLayersFramesAreTakenOutAndRenamed() {
        Outcome o = run(ctx -> {
            ctx.engine().frames(new Engine.Frames() {
                @Override
                public boolean ours(StackTraceElement frame) {
                    return Engine.Frames.ENGINE.ours(frame) || frame.getMethodName().equals("layer");
                }

                @Override
                public String name(String className) {
                    return className.replace("java.lang.IllegalState", "Renamed");
                }
            });
            layer(ctx);
        });
        Thrown t = o.thrown();
        assertEquals("RenamedException", t.className());
        assertEquals("fails", t.getStackTrace()[0].getMethodName());
        for (StackTraceElement f : t.getStackTrace()) {
            assertFalse(f.getMethodName().equals("layer"), Arrays.toString(t.getStackTrace()));
        }
    }

    private static void layer(Ctx ctx) {
        fails(ctx);
    }
}
