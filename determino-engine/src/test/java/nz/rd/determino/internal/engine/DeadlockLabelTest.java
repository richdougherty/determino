package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** One deadlock is one outcome: its label lists the waiting threads in one order, whichever of them was started first. */
@Tag("reproducer")
class DeadlockLabelTest {
    @Test
    void theOrderInWhichParentsStartedTheirThreadsIsNotInTheLabel() {
        SearchResult r = Explorer.of(main -> {
                    for (int i = 0; i < 2; i++) {
                        main.spawn(null, parent -> {
                            parent.step(Op.change("write", "x"));
                            parent.spawn(null, c -> c.await(Op.use("wait", "never"), () -> false, Engine.NEVER));
                        });
                    }
                })
                .bound(2)
                .reduction(Reduction.NONE)
                .run();
        assertTrue(r.runs() > 1, r.toString());
        assertEquals(
                Set.of("DEADLOCK(t.0.0 waits to wait never; t.1.0 waits to wait never) "),
                r.outcomes().keySet());
    }
}
