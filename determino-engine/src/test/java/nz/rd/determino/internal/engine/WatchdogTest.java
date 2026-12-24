package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class WatchdogTest {
    /**
     * A thread busy with no step for longer than the watchdog's hang limit (6 s), saying so ({@link Engine.Spi#busy}),
     * is not ended as a hang: its own limit decides. Seen as ProgramSubsetTest's bare spin in a THREAD_SAFE class
     * (2^28 rounds before the run ends naming the treatment) failing with an empty hang message on a loaded machine,
     * where the rounds took longer than 6 s.
     */
    @Test
    void aThreadThatSaysItIsBusyIsNotAHang() {
        Body body = main -> {
            long end = System.nanoTime() + 7_000_000_000L;
            for (long round = 0; System.nanoTime() < end; round++) { // On the CPU, as a counted loop is: not blocked.
                if ((round & 0xFFFF) == 0) {
                    main.engine().busy();
                }
                Thread.onSpinWait();
            }
            main.emit("done");
        };
        Outcome o = Engine.run(body, new Config(Oracle.usual()));
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        assertEquals(java.util.List.of("done"), o.output());
    }

    private static final long S = 1_000_000_000L;

    /** After how many seconds a stretch with no step is a hang, if the run's threads have had {@code cpu(t)} by second t. */
    private static int hangsAfter(java.util.function.LongUnaryOperator cpu) {
        Watchdog.Quiet quiet = new Watchdog.Quiet(0);
        for (long tenths = 4; ; tenths++) { // Every 100 ms, from when the host first looks.
            long now = tenths * S / 10;
            if (quiet.hung(now, cpu.applyAsLong(now))) {
                return (int) (now / S);
            }
        }
    }

    /**
     * On a machine with more to do than processors a run's first steps (classes to load and rewrite) took more than the
     * hang limit though its thread was running: EscapesTest, ClassNamesTest and OutsideControlTest failed so, on 4 cores
     * with a load of 11. A thread gets its 6 seconds in processor time.
     */
    @Test
    void aThreadStarvedOfAProcessorIsNotAHang() {
        assertEquals(6, hangsAfter(now -> now)); // Alone on the machine: a loop is found as soon as before.
        assertEquals(18, hangsAfter(now -> 7 * S + now * 3 / 10)); // Three tenths of a processor (from 7 s used before).
        assertEquals(60, hangsAfter(now -> now / 100)); // Hardly any: there is an end to it.
        assertEquals(6, hangsAfter(now -> 5 * S)); // None: stuck, in a native call say.
        assertEquals(6, hangsAfter(now -> -1)); // Unknown.
        assertEquals(6, hangsAfter(now -> Math.min(now, 2 * S))); // It ran, then stuck.
    }

    /** A thread that loops with no step is still found, and in seconds. */
    @Test
    void aLoopWithNoStepIsAHang() {
        java.util.concurrent.atomic.AtomicBoolean over = new java.util.concurrent.atomic.AtomicBoolean();
        long start = System.nanoTime();
        IllegalStateException e = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> {
            try {
                Engine.run(main -> {
                    while (!over.get()) {
                        Thread.onSpinWait();
                    }
                }, new Config(Oracle.usual()));
            } finally {
                over.set(true);
            }
        });
        org.junit.jupiter.api.Assertions.assertTrue(e.getMessage().contains("no step for 6 seconds"), e.getMessage());
        org.junit.jupiter.api.Assertions.assertTrue(System.nanoTime() - start >= 6 * S);
    }

    /**
     * On a busy machine a carrier woken for a thread may take long to come to it: it stands in the wait it was idle in, or in
     * what makes it fresh, and that isn't the program blocked outside the run. Was: LOST_CONTROL, an outcome of the load.
     */
    @Test
    @Tag("reproducer")
    void aCarrierNotYetAtItsThreadIsNotLostControl() {
        Runnable fresh = Carrier.beforeReuse;
        Carrier.beforeReuse = () -> java.util.concurrent.locks.LockSupport.parkNanos(new Object(), S);
        try {
            Outcome o = Engine.run(main -> main.emit("done"), new Config(Oracle.usual()));
            assertEquals("done", o.label());
        } finally {
            Carrier.beforeReuse = fresh;
        }
    }

    /** It was between two waits, for nothing yet, when first asked, and in the wait for its turn when its state was read. */
    @Test
    @Tag("reproducer")
    void aThreadThatHasJustComeToWaitForItsTurnIsNotBlocked() {
        Object baton = new Object(), other = new Object();
        assertNull(waitingFor(baton, Thread.State.WAITING, null, baton));
        assertNull(waitingFor(baton, Thread.State.WAITING, baton, baton));
        assertNull(waitingFor(baton, Thread.State.RUNNABLE, null, null));
        assertEquals(Thread.State.WAITING, waitingFor(baton, Thread.State.WAITING, null, null)); // Its own park().
        assertEquals(Thread.State.BLOCKED, waitingFor(baton, Thread.State.BLOCKED, other, other));
    }

    private static Thread.State waitingFor(Object baton, Thread.State state, Object... blockers) {
        java.util.Iterator<Object> each = java.util.Arrays.asList(blockers).iterator();
        return Watchdog.waitingFor(each::next, () -> state, baton);
    }
}
