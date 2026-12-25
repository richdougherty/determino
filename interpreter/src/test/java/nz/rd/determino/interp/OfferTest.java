package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import nz.rd.determino.interp.sched.Chooser;
import nz.rd.determino.interp.sched.Offer;
import nz.rd.determino.interp.sched.Offer.Mover;
import nz.rd.determino.interp.sched.Offer.What;
import nz.rd.determino.interp.sched.Sleep.Footprint;
import org.junit.jupiter.api.Test;

/** What could happen next is offered with who would move and what the move is ({@link Offer}). */
class OfferTest {
    @Test
    void theMachinesNumbersAreReadInOnePlace() {
        assertEquals("thread 2 steps", Offer.of(2, Footprint.NOTHING).toString());
        Offer store = Offer.of((1L << 32) | 1 | (5L << 34), Footprint.NOTHING);
        assertEquals(Mover.PROCESSOR, store.mover());
        assertEquals(What.FINISHES, store.what());
        assertEquals(1, store.thread());
        assertEquals("machine: power fails", Offer.of(3L << 58, Footprint.ALL).toString());
        assertEquals("jvm: collects", Offer.of(4L << 58, Footprint.ALL).toString());
        assertEquals("jvm: wakes for no reason for thread 2", Offer.of((1L << 58) | 2, Footprint.ALL).toString());
        assertEquals("time: wait runs out for thread 3", Offer.of((5L << 58) | 3, Footprint.NOTHING).toString());
        assertEquals("time: clock is set", Offer.of((6L << 58) | 1, Footprint.NOTHING).toString());
        assertEquals("system: disk refuses", Offer.of(7L << 58, Footprint.ALL).toString());
        assertEquals("system: disk fills", Offer.of(8L << 58, Footprint.ALL).toString());
        Offer early = Offer.of((2L << 60) ^ (4L << 48) ^ 77 ^ (1L << 40), Footprint.NOTHING);
        assertEquals(What.SHOWN_EARLY, early.what());
        assertEquals(4, early.thread());
    }

    /** A chooser sees the threads' steps, the processor's and the world's side by side, and can tell them apart. */
    @Test
    void aChooserSeesWhoWouldMove() {
        List<Offer> met = new ArrayList<>();
        Chooser first = new Chooser() {
            @Override
            public int choose(String kind, int n) {
                return 0;
            }

            @Override
            public int pick(List<Offer> offers) {
                met.addAll(offers);
                return 0;
            }
        };
        new Referee(Platform.hotspot(Arch.X86_64, Tier.C2), PlainTest.SOURCE).run("probe.SB", first);
        assertEquals(true, met.stream().anyMatch(o -> o.mover() == Mover.THREAD), "a thread's step");
        assertEquals(true, met.stream().anyMatch(o -> o.mover() == Mover.PROCESSOR && o.what() == What.FINISHES && o.thread() >= 0), "a store that could land");
        Referee slow = new Referee(Platform.sequential(), PlainTest.SOURCE);
        slow.world = World.parse("timeouts");
        met.clear();
        slow.run("probe.world.TimedAwait", first);
        assertEquals(true, met.stream().anyMatch(o -> o.mover() == Mover.TIME && o.what() == What.WAIT_RUNS_OUT && o.thread() >= 0),
                "time, as one who could move while threads still can: " + met.stream().map(Offer::toString).distinct().toList());
    }
}
