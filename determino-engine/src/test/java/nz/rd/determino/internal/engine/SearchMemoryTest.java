package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Test;

/** A search holds little of the runs it has made, however many: a run's threads, and all they reach, go when it ends. */
class SearchMemoryTest {
    private static final int LOOK_AT = 1_500;

    /** Was: nearly every run made so far was still held, by the tree of runs and by what each showed of its threads. */
    @Test
    void aParallelSearchLetsGoOfTheRunsItHasMade() {
        long held = held(4);
        assertTrue(held < LOOK_AT / 10, held + " of " + LOOK_AT + " runs held");
    }

    @Test
    void aSearchOnOneThreadLetsGoOfTheRunsItHasMade() {
        long held = held(1);
        assertTrue(held < LOOK_AT / 10, held + " of " + LOOK_AT + " runs held");
    }

    /**
     * Was: the runs that came after one still being made, made by the search's other threads meanwhile, were held whole until
     * it ended, so one slow run could fill the memory: 805 of 1500 here. On a machine where threads pause now and then
     * (Windows) the test above met it by itself.
     */
    @Test
    void theRunsThatWaitForASlowOneAreLetGoOfToo() {
        long held = held(4, LOOK_AT / 2);
        assertTrue(held < LOOK_AT / 10, held + " of " + LOOK_AT + " runs held");
    }

    /** Was: a thread's view, kept past the run (a search does, to say what raced), held the thread and all it reached. */
    @Test
    void aViewKeptPastItsRunHoldsNothingOfTheRun() {
        List<Choice.View> kept = new ArrayList<>();
        List<Integer> depths = new ArrayList<>();
        WeakReference<Object> run = runKeepingViews(kept, depths);
        System.gc();
        assertNull(run.get());
        assertTrue(depths.stream().anyMatch(d -> d > 0)); // They showed a stack while it ran.
        for (Choice.View v : kept) {
            assertEquals(0, v.stack().length); // Not that of what its host thread runs now.
        }
    }

    /**
     * Was: a carrier said the run was over a moment before its own frame let go of the run's work, so that a collection
     * just then found the run held: some 5 in 100, on a busy machine.
     */
    @Test
    void aRunIsLetGoByTheTimeItIsSaidToBeOver() {
        AtomicBoolean over = new AtomicBoolean();
        for (int i = 0; i < 2 * Runtime.getRuntime().availableProcessors(); i++) {
            Thread busy = new Thread(() -> {
                while (!over.get()) {
                    Thread.onSpinWait();
                }
            });
            busy.setDaemon(true);
            busy.start();
        }
        try {
            int held = 0;
            for (int i = 0; i < 150; i++) {
                WeakReference<Object> run = runKeepingViews(new ArrayList<>(), new ArrayList<>());
                System.gc();
                held += run.get() == null ? 0 : 1;
            }
            assertEquals(0, held, "of 150 runs held");
        } finally {
            over.set(true);
        }
    }

    private static WeakReference<Object> runKeepingViews(List<Choice.View> kept, List<Integer> depths) {
        Object made = new Object();
        Engine.Listener keep = agent -> {
            kept.add(agent);
            depths.add(agent.stack().length);
        };
        Engine.run(
                main -> {
                    main.spawn("a", c -> c.step(Op.change("write " + made.getClass(), "x")));
                    main.step(Op.change("write " + made.getClass(), "x"));
                },
                new Config(Oracle.usual()).listening(keep));
        return new WeakReference<>(made);
    }

    /** Asked a few times: a JVM may take one {@code System.gc()} for no more than advice, and a run may be ending just then. */
    private static int stillHeld(List<WeakReference<Object>> runs) {
        int held = runs.size();
        for (int i = 0; i < 5 && held >= LOOK_AT / 10; i++) {
            System.gc();
            held = (int) runs.stream().filter(r -> r.get() != null).count();
        }
        return held;
    }

    /** How many runs' threads are still held as run {@link #LOOK_AT} starts. */
    private static long held(int threads) {
        return held(threads, -1);
    }

    /** The same, where run {@code slow} goes on until then. */
    private static long held(int threads, int slow) {
        List<WeakReference<Object>> runs = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger made = new AtomicInteger();
        AtomicInteger held = new AtomicInteger(-1);
        CountDownLatch looked = new CountDownLatch(1);
        Explorer.of(main -> {
                    Object run = new Object(); // Each thread's body holds it, as a program's threads hold its machine.
                    runs.add(new WeakReference<>(run));
                    int n = made.incrementAndGet();
                    if (n == slow) {
                        awaitQuietly(looked);
                    }
                    if (n == LOOK_AT) {
                        // Those made so far: the other threads of the search go on making runs during and after it.
                        List<WeakReference<Object>> before = List.copyOf(runs);
                        held.set(stillHeld(before));
                        looked.countDown();
                    }
                    boolean[] open = new boolean[1];
                    for (int t = 0; t < 4; t++) {
                        String name = "t" + t;
                        main.spawn(name, c -> {
                            c.step(Op.change("write " + run.getClass(), "x"));
                            c.await(Op.use("wait for", "open"), () -> open[0], Engine.NEVER);
                            c.step(Op.change("write " + run.getClass(), name));
                            c.step(Op.change("write " + run.getClass(), "x"));
                        });
                    }
                    main.step(Op.change("open", "open"));
                    open[0] = true;
                })
                .bound(3)
                .maxRuns(2 * LOOK_AT)
                .threads(threads)
                .run();
        assertTrue(held.get() >= 0, "the search made only " + made + " runs");
        return held.get();
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(4, TimeUnit.SECONDS); // Less than what the engine takes for a run that hangs.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
