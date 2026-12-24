package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

class AgentOrderTest {
    /** An agent whose enabled() throws once, as a guard can. */
    private static final class Throws extends Engine.Internal {
        boolean thrown;

        Throws() {
            super("throws", Engine.Rank.LAZY);
        }

        @Override
        protected Op pending() {
            return Op.change("tick", "x");
        }

        @Override
        protected boolean enabled() {
            if (!thrown) {
                thrown = true;
                throw new IllegalStateException("a guard threw");
            }
            return true;
        }

        @Override
        protected void step(Engine.Spi engine) {}
    }

    /**
     * {@code enabled()} reuses one list for the outermost call; an agent that throws out of the making of it must not
     * leave the list marked as in use, or every later call makes a list of its own.
     */
    @Test
    void anAgentThatThrowsDoesNotLeaveTheScratchListTaken() {
        AgentOrder order = new AgentOrder(false, null);
        Throws agent = new Throws();
        order.add(agent);
        assertThrows(IllegalStateException.class, order::enabled);
        List<Engine.Agent> first = order.enabled();
        assertEquals(List.of(agent), first);
        assertSame(first, order.enabled());
    }
}
