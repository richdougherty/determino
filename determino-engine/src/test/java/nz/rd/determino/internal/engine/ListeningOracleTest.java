package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/** An oracle that is also a listener hears each step once, whether or not the config already lists it. */
class ListeningOracleTest {
    /** The usual order, counting the steps it hears. */
    private static final class Counting implements Oracle, Engine.Listener {
        int heard;

        @Override
        public int next(Choice.Next c) {
            return 0;
        }

        @Override
        public int resolve(Choice.Resolve c) {
            return 0;
        }

        @Override
        public void onStep(Choice.View agent) {
            heard++;
        }
    }

    private static int steps(Body p) {
        AtomicInteger n = new AtomicInteger();
        Engine.run(p, new Config(Oracle.usual()).listening(agent -> n.incrementAndGet()));
        return n.get();
    }

    @Test
    void listeningFirstTwiceListsOnce() {
        Counting c = new Counting();
        Config once = new Config(c).listeningFirst(c);
        assertSame(once, once.listeningFirst(c));
        assertEquals(1, once.listeners().size());
    }

    @Test
    void anOracleThatListensHearsEachStepOnce() {
        Body p = Programs.racyCounter(10);
        int steps = steps(p);
        assertTrue(steps > 0);

        Counting implicit = new Counting();
        Engine.run(p, new Config(implicit));
        assertEquals(steps, implicit.heard);

        Counting explicit = new Counting();
        Engine.run(p, new Config(explicit).listening(explicit));
        assertEquals(steps, explicit.heard);

        Counting first = new Counting();
        Engine.run(p, new Config(first).listeningFirst(first));
        assertEquals(steps, first.heard);
    }

    @Test
    void surwListedByHandRunsAsSurw() {
        Body p = Programs.racyCounter(10);
        Oracle.Profile profile = Oracle.Profile.of(o -> Engine.run(p, new Config(o)));
        for (long seed = 0; seed < 20; seed++) {
            Oracle a = Oracle.surw(seed, profile);
            Oracle b = Oracle.surw(seed, profile);
            Outcome plain = Engine.run(p, new Config(a));
            Outcome listed = Engine.run(p, new Config(b).listeningFirst((Engine.Listener) b));
            assertEquals(plain.schedule(), listed.schedule(), "seed " + seed);
        }
    }
}
