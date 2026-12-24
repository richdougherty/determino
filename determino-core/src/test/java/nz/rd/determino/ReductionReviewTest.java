package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.internal.engine.Body;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Explorer;
import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Test;

/** As {@code ReductionReviewTest}, for what needs this package: holds, and compiled programs. */
class ReductionReviewTest {
    /**
     * A thread held by an {@link Order} waits for the step that lets it go, and that is a race with the step. The
     * search asked who was waiting after the order had already let the thread go.
     */
    @Test
    void aHeldThreadIsWaitingWhenTheStepItWaitsForIsTaken() {
        Body program = main -> {
            Toy.Memory m = Toy.sc();
            Toy.Var e = new Toy.Var("e"), v = new Toy.Var("v"), q = new Toy.Var("q");
            int[] r = new int[1];
            List<Ctx> ts = new ArrayList<>();
            ts.add(main.spawn("u", c -> {
                m.write(c, e, 1, null);
                m.write(c, v, 1, null);
            }));
            ts.add(main.spawn("h", c -> {
                m.write(c, v, 2, null);
                m.read(c, q, null);
                r[0] = m.read(c, v, null);
            }));
            for (Ctx t : ts) {
                Toy.join(main, t);
            }
            main.emit("h read v=" + r[0]);
        };
        Order order = Order.of()
                .event("u writes e", "u", Script.about("write").and(Script.on("e")))
                .event("h reads q", "h", Script.about("read").and(Script.on("q")))
                .before("u writes e", "h reads q");
        for (int bound = 1; bound <= 2; bound++) {
            List<java.util.Set<String>> found = new ArrayList<>();
            for (Reduction reduction : new Reduction[] {Reduction.NONE, Reduction.NEEDED_DEPARTURES}) {
                found.add(Explorer.of(program).bound(bound).reduction(reduction).configure(c -> {
                    Order.Run state = order.start();
                    return c.holding(state).listening(state);
                }).run().outcomes().keySet());
            }
            assertEquals(found.get(0), found.get(1), "bound " + bound);
        }
    }

    /** A spin that gives up and reads the time, beside another thread: the turn's length, on compiled code. */
    @Test
    void aSpinThatReadsTheTime() {
        Scenario s = Scenario.main(examples.spin.SpinTime.class);
        for (int bound = 1; bound <= 2; bound++) {
            assertEquals(s.explore(bound, Reduction.NONE).outcomes().keySet(), s.explore(bound, Reduction.NEEDED_DEPARTURES).outcomes().keySet(),
                    "bound " + bound);
        }
    }
}
