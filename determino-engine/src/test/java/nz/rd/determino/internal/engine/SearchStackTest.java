package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/** A search on one thread walks its runs as one on several threads does: in a loop, not a recursion a bound deep. */
class SearchStackTest {
    @Test
    void aDeepBoundOnALongRunDoesNotOverflowTheSearchingThreadStack() throws Exception {
        // A spinner whose every turn the clock could take instead: with a bound deeper than the turns, the search's
        // first leaves are as deep as the run. Before: explore() recursed once per departure, and on a thread with a
        // small stack the search died of StackOverflowError within its first three thousand runs.
        //
        // The stack is 128 KiB, the size at which the recursive explore() overflows and this loop doesn't, on both
        // Linux and Windows (measured 2026-12-20, Temurin 21, arm64; the recursion put back from before 4f266c7d):
        //   recursive: Linux fails up to 160 KiB, passes from 192; Windows fails up to 128, passes from 160
        //   loop:      Linux passes from 64 KiB;                   Windows fails at 64,  passes from 96
        // It was 64 KiB, and on Windows that thread overflowed before its first run: HotSpot there keeps 96 KiB of
        // every thread's stack for its guard zones (shadow 20 + yellow 2 + red 1 + reserved 1 pages of 4 KiB) and,
        // unlike on Linux, doesn't raise a smaller request to its minimum.
        Body spinner = main -> {
            Ctx sleeper = main.spawn("sleeper", t -> Toy.sleep(t, 3_000_000_000L));
            for (int i = 0; i < 3_500; i++) {
                main.pause(Op.use("spin", "flag"));
            }
            Toy.join(main, sleeper);
            main.emit("done");
        };
        SearchResult[] out = new SearchResult[1];
        Throwable[] failed = new Throwable[1];
        Thread search = new Thread(
                null,
                () -> {
                    try {
                        out[0] = Explorer.of(spinner).bound(4_000).maxRuns(3_300).run();
                    } catch (Throwable t) {
                        failed[0] = t;
                    }
                },
                "search",
                128 << 10);
        search.start();
        search.join();
        assertNull(failed[0], () -> String.valueOf(failed[0]));
        assertEquals(3_300, out[0].runs());
    }
}
