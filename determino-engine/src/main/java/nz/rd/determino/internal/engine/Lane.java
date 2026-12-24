package nz.rd.determino.internal.engine;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedDeque;
import nz.rd.determino.internal.engine.SystemProperties;

/**
 * The host threads that one run at a time uses: its carriers, kept for the next run on this lane, and, for the length of
 * a run, the thread that waits for it. Only one of them runs at a time, so they lose nothing by sharing a processor, and
 * gain much: a run's threads wake each other some ten times, and to wake a thread on another processor, which has gone to
 * sleep meanwhile, took 20 to 90 µs on the machine measured, against 2 on the same one.
 *
 * <p>With {@code -Ddetermino.internal.pinRuns=true}, on Linux, the lane's threads are kept to one processor during a run:
 * the one the waiting thread is on when the run begins, or a free one if another lane has that. The waiting thread gets
 * its own processors back at the end of each run, so the system may move it, and the lane follows. An experiment: off
 * by default. No run can tell: nothing of a schedule depends on where threads run.
 */
final class Lane {
    /** Whether runs that begin now are pinned: a test may set it, where {@link Affinity#available}. */
    static volatile boolean pin = SystemProperties.flag(SystemProperties.INTERNAL_PIN_RUNS, false) && Affinity.available();

    /** The one lane of every run where threads aren't pinned: they share its idle carriers. */
    private static final Lane SHARED = new Lane();

    private static final ConcurrentLinkedDeque<Lane> FREE = new ConcurrentLinkedDeque<>();
    /** The processors of the runs in progress. Guarded by itself. */
    private static final Set<Integer> TAKEN = new HashSet<>();

    final ConcurrentLinkedDeque<Carrier> idle = new ConcurrentLinkedDeque<>();
    final ConcurrentLinkedDeque<Carrier> idleDaemons = new ConcurrentLinkedDeque<>();
    /** The processor its threads keep to, or -1. */
    volatile int processor = -1;
    /** The waiting thread's processors before the run, if {@link #processor} says that it is kept to one. */
    private Object before;

    private Lane() {}

    /** The lane for a run that the calling thread will wait for: give it back with {@link #leave}, on the same thread. */
    static Lane enter() {
        if (!pin) {
            return SHARED;
        }
        Lane l = FREE.pollFirst();
        if (l == null) {
            l = new Lane();
        }
        if (l.before == null) {
            l.before = Affinity.mask();
        }
        l.processor = Affinity.get(l.before) ? choose(l.before) : -1;
        if (l.processor >= 0) {
            Affinity.pin(l.processor);
        }
        return l;
    }

    /** The processor the caller is on, or the first free one it may use; -1, and no pinning, if all are taken. */
    private static int choose(Object allowed) {
        int here = Affinity.current();
        synchronized (TAKEN) {
            if (here >= 0 && TAKEN.add(here)) {
                return here;
            }
            for (int i = 0; i < Affinity.MOST; i++) {
                if (Affinity.has(allowed, i) && TAKEN.add(i)) {
                    return i;
                }
            }
        }
        return -1;
    }

    void leave() {
        if (this == SHARED) {
            return;
        }
        if (processor >= 0) {
            synchronized (TAKEN) {
                TAKEN.remove(processor);
            }
            Affinity.set(before);
        }
        FREE.addFirst(this);
    }
}
