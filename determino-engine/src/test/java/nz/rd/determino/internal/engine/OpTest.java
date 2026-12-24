package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class OpTest {
    @Test
    void anOrderDoesNotDisturbASpinnerButStillConflicts() {
        Op.Ordering writes = new Op.Ordering("the order of writes");
        Op drainElsewhere = Op.change("store reaches memory:", "y").changing(writes);
        Op spinRead = Op.use("read", "x").using(writes);
        // The search still keeps the two in order...
        assertTrue(drainElsewhere.conflicts(spinRead));
        // ...but a store to y changes nothing a spinner reading x saw.
        assertFalse(drainElsewhere.disturbs(spinRead));
        // A store to x does.
        assertTrue(Op.change("store reaches memory:", "x").changing(writes).disturbs(spinRead));
    }

    @Test
    void ordersAreEqualOnlyToThemselves() {
        Op a = Op.change("w", new Op.Ordering("o"));
        Op b = Op.use("r", new Op.Ordering("o"));
        assertFalse(a.conflicts(b));
    }

    /** An op made with no target but a change in {@code also} changes something. */
    @Test
    void aChangeInAlsoCountsWithNoTarget() {
        Op op = new Op("w", null, false, null, java.util.List.of(new Op.Touch("x", true)));
        assertTrue(op.changesAnything());
        assertFalse(new Op("r", null, false, null, java.util.List.of(new Op.Touch("x", false))).changesAnything());
    }
}
