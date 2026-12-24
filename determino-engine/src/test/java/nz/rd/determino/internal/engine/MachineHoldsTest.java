package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Schedule;
import org.junit.jupiter.api.Test;

/** A machine's agent held by a run's hold is recorded by stretches of choices, and a replay holds it over the same ones. */
class MachineHoldsTest {
    private static final class Buffer extends Engine.Internal {
        Buffer() {
            super("buffer of t.0", Engine.Rank.EAGER);
        }

        @Override
        protected Op pending() {
            return null;
        }

        @Override
        protected boolean enabled() {
            return true;
        }

        @Override
        protected void step(Engine.Spi engine) {}
    }

    /**
     * Held at choices 2 to 4 and 7 on, asked twice at each and never at 5 (it couldn't step there): two stretches,
     * the second to the end, and a replay of them answers as the hold did at every choice it was asked at.
     */
    @Test
    void aReplayHoldsOverTheRecordedStretches() {
        Buffer b = new Buffer();
        boolean[] heldAt = {false, false, true, true, true, false, false, true, true};
        int[] at = {0};
        Choice.Key[] keys = new Choice.Key[heldAt.length];
        for (int i = 0; i < keys.length; i++) {
            keys[i] = new Choice.Key("t.1", i, -1);
        }
        Engine.Hold hold = (agent, op) -> agent.equals(b.name) && heldAt[at[0]] ? "held by the test" : null;
        MachineHolds run = new MachineHolds(hold, List.of(), () -> keys[at[0]]);
        List<Boolean> answers = new ArrayList<>();
        for (at[0] = 0; at[0] < keys.length; at[0]++) {
            if (at[0] != 5) {
                answers.add(run.held(b));
                assertEquals(heldAt[at[0]], run.held(b));
            }
        }
        assertEquals(
                List.of(
                        new Schedule.Hold(b.id, keys[2], keys[6], "held by the test"),
                        new Schedule.Hold(b.id, keys[7], null, "held by the test")),
                run.record());

        MachineHolds replay = new MachineHolds(null, run.record(), () -> keys[at[0]]);
        List<Boolean> replayed = new ArrayList<>();
        for (at[0] = 0; at[0] < keys.length; at[0]++) {
            if (at[0] != 5) {
                replayed.add(replay.held(b));
            }
        }
        assertEquals(answers, replayed);
        assertEquals(run.record(), replay.record());
    }
}
