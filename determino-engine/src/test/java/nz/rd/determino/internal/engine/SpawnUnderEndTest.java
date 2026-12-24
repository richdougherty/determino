package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * The host may end a run while one of its threads is spawning another ({@code Engine.end} from the watchdog, on an
 * interrupt or a real block): the engine's list of threads is written by the spawning thread and copied or iterated
 * by the host's. A plain ArrayList could be torn under the host's copy (a null element, and a NullPointerException in
 * the watchdog); the list copies on write now.
 *
 * <p>The torn copy is a memory race no schedule reproduces. What a schedule can show is the same contract, that a
 * reader of the list is unaffected by a spawn in the middle of its reading: the reading is held open across a spawn
 * here, in one known order. A plain ArrayList fails that every time (ConcurrentModificationException).
 */
class SpawnUnderEndTest {
    @Test
    void theThreadListCanBeReadAcrossASpawn() {
        AtomicReference<Throwable> threw = new AtomicReference<>();
        AtomicReference<List<String>> seen = new AtomicReference<>();
        Outcome o = Engine.run(main -> {
            Engine engine = ((ProgramThread) main).engine;
            List<String> names = new ArrayList<>();
            try {
                Iterator<ProgramThread> reading = engine.threads.iterator();
                names.add(reading.next().name()); // The reader is part way through...
                Ctx child = main.spawn("child", t -> {}); // ...when a thread is spawned...
                while (reading.hasNext()) { // ...and it reads on.
                    names.add(reading.next().name());
                }
                Toy.join(main, child);
            } catch (Throwable t) {
                threw.set(t);
            }
            seen.set(names);
        }, new Config(Oracle.usual()));
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        assertNull(threw.get(), () -> "reading the threads across a spawn threw " + threw.get());
        assertEquals(List.of("main"), seen.get(), "the reader sees the list as it was when it began");
    }

    /**
     * A thread standing aside (a spin, by the heuristic) is asked for its op several times a step; it composed the
     * op and what it stands aside on each time. The same op and the same standing give the same composed op.
     */
    @Test
    void aThreadStandingAsideComposesItsOpOnce() {
        Engine.run(main -> {
                    ProgramThread me = (ProgramThread) main;
                    me.standing = Op.local("waiting").using(Op.ANYTHING); // What SpinTurn's standAside leaves.
                    Op first = me.pending();
                    for (int i = 0; i < 5; i++) {
                        if (first != me.pending()) {
                            throw new AssertionError("pending() composed a new op for the same op and standing");
                        }
                    }
                },
                new Config(Oracle.usual()));
    }
}
