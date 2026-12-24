package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/** The engine as the layer above it uses it ({@link Engine.Spi}), and a config's settings, each read and set by one name. */
class SpiTest {
    @Test
    void servicesAreFoundByType() {
        Object[] found = new Object[4];
        Engine.run(ctx -> {
            ctx.engine().attach(StringBuilder.class, new StringBuilder("machine"));
            found[0] = ctx.engine().service(StringBuilder.class).toString();
            found[1] = ctx.engine().service(String.class);
            found[2] = Engine.current() == ctx;
            found[3] = ctx.engine().over();
        }, new Config(Oracle.usual()));
        assertEquals("machine", found[0]);
        assertNull(found[1]);
        assertEquals(true, found[2]);
        assertEquals(false, found[3]);
    }

    @Test
    void eachThreadOfARunIsCurrentOnItsOwnCarrier() {
        Object[] found = new Object[3];
        for (int run = 0; run < 3; run++) { // Later runs reuse the carriers of earlier ones.
            Engine.run(ctx -> {
                Ctx child = ctx.spawn("child", c -> found[1] = Engine.current() == c);
                found[0] = Engine.current() == ctx;
                while (!ctx.ended(child)) {
                    ctx.step(Op.use("read", "done"));
                }
            }, new Config(Oracle.usual()));
            assertEquals(true, found[0]);
            assertEquals(true, found[1]);
        }
        Thread t = new Thread(() -> found[2] = Engine.current());
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
        assertNull(found[2]);
    }

    @Test
    void unsteppedRoundsCountUntilTheNextChoice() {
        long[] found = new long[4];
        Engine.run(ctx -> {
            found[0] = ctx.unsteppedRound();
            found[1] = ctx.unsteppedRound();
            found[2] = ctx.unsteppedRound();
            ctx.choose("which", java.util.List.of("a", "b"), 0.5);
            found[3] = ctx.unsteppedRound();
        }, new Config(Oracle.usual()));
        assertEquals(1, found[0]);
        assertEquals(2, found[1]);
        assertEquals(3, found[2]);
        assertEquals(1, found[3], "a choice starts the count again");
    }

    @Test
    void aRunEndedThroughTheSpiSaysHow() {
        Outcome o = Engine.run(ctx -> {
            ctx.step(Op.local("before"));
            ctx.engine().fail(Outcome.Kind.UNSUPPORTED, "said so");
        }, new Config(Oracle.usual()));
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind());
        assertEquals("said so", o.detail());
    }

    @Test
    void configAccessorsAreNamedAsItsSettings() {
        Engine.Hold hold = (thread, op) -> null;
        java.util.function.Predicate<Op> where = op -> false;
        Config c = new Config(Oracle.usual());
        assertEquals(Engine.NEVER, c.timeLimit());
        assertFalse(c.busyTime());
        assertNull(c.spinWaits());
        assertNull(c.holding());
        c = c.timeLimit(5).busyTime(true).spinWaits(where).holding(hold).stepLimit(7).oldestFirst(false);
        assertEquals(5, c.timeLimit());
        assertTrue(c.busyTime());
        assertSame(where, c.spinWaits());
        assertSame(hold, c.holding());
        assertEquals(7, c.stepLimit());
        assertFalse(c.oldestFirst());
    }
}
