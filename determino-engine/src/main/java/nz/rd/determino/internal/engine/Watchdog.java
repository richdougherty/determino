package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Stepper;

/**
 * The host's side of a run: it waits for the run to end, ends it if a thread of it blocks for real outside the
 * engine's control or no step is taken for several seconds with nothing to explain it, then waits for the run's
 * threads to leave their carriers and says whether they all did. One per run.
 */
final class Watchdog {
    /**
     * How long the host waits with no step taken, and nothing else to explain it, before calling the run hung: time
     * its threads had a processor, if they are getting one ({@link Quiet}).
     */
    private static final long HANG_NANOS = 6_000_000_000L;
    /** How long no step is taken before the host looks for a carrier blocked outside the run's control. */
    private static final long BLOCKED_NANOS = 300_000_000L;

    /**
     * How long one run goes on before the host says so, once: a loop of a billion turns that touches nothing shared would
     * otherwise be minutes of silence before its step limit. The run itself never knows.
     */
    static volatile long noteAfterNanos = 5_000_000_000L;
    /** Where that is said. */
    static volatile java.io.PrintStream noteTo = System.err;

    private final Engine engine;
    /** How many of the run's carriers wait for the host to answer a choice ({@link Stepper}): no step then is not a hang. */
    private volatile int hostWaits;
    /** Whether to say when the run has taken a step ({@link Log}): how far one came that then stalls. */
    boolean logFirstStep;

    Watchdog(Engine engine) {
        this.engine = engine;
    }

    /** Whether the caller (holding the baton) waits for the host to answer it: the watchdog doesn't count that time. */
    synchronized void waitingForHost(boolean on) {
        hostWaits += on ? 1 : -1;
    }

    /** Signs of progress that aren't steps ({@link Engine.Spi#busy}). */
    private volatile long busy;

    /** A thread is busy with no step, toward a limit of its own: not a hang. Racy increments only lose a sign. */
    @SuppressWarnings("NonAtomicOperationOnVolatileField")
    void busy() {
        busy++;
    }

    /**
     * Waits for the run to end and its threads to leave their carriers, then runs what the layer above asked for at
     * the end ({@link Engine.Spi#whenOver}).
     *
     * @throws IllegalStateException if the run hung; it has been ended first
     */
    void await() {
        boolean clean = false;
        try {
            Quiet quiet = new Quiet(System.nanoTime());
            long lastSteps = -1;
            long lastBusy = -1;
            long started = System.nanoTime();
            boolean noted = false;
            // Woken once, when the run has ended and its carriers have left it: not at its end, to wait again for them.
            while (!engine.over.await(100, TimeUnit.MILLISECONDS) && engine.ended.getCount() != 0) {
                if (hostWaits > 0) {
                    started = System.nanoTime(); // Someone steps through it.
                } else if (!noted && System.nanoTime() - started >= noteAfterNanos) {
                    noted = true;
                    noteTo.println(longRun());
                }
                if (logFirstStep && engine.steps > 0) {
                    logFirstStep = false;
                    Log.say("the program has begun: step " + engine.steps);
                }
                if (engine.steps != lastSteps || hostWaits > 0 || busy != lastBusy) {
                    lastSteps = engine.steps;
                    lastBusy = busy;
                    quiet = new Quiet(System.nanoTime());
                    continue;
                }
                long now = System.nanoTime();
                if (now - quiet.since <= BLOCKED_NANOS) {
                    continue;
                }
                if (blockedOutside()) {
                    continue; // Ended the run.
                }
                if (!quiet.hung(now, cpuNanos(), inNativeCode() != null)) {
                    continue;
                }
                String hang = hang();
                // Wakes every parked carrier to unwind, so none is left holding the JVM open.
                engine.end(Outcome.Kind.LOST_CONTROL, hang);
                throw new IllegalStateException(hang);
            }
            unwound();
            clean = leftNothing();
        } catch (InterruptedException ie) {
            engine.end(Outcome.Kind.PRUNED, "interrupted while waiting for the run");
            try {
                unwound(); // What the run's oracle kept is the caller's to read once none of its threads adds to it.
            } catch (InterruptedException again) {
                // Asked twice: at once, then.
            }
            Thread.currentThread().interrupt();
        } finally {
            engine.spi.over(clean);
        }
    }

    /** Waits for the threads of a run that is over to unwind, for a second each at most. */
    private void unwound() throws InterruptedException {
        for (ProgramThread t : new ArrayList<>(engine.threads)) {
            if (t.ended != null) {
                t.ended.await(1000, TimeUnit.MILLISECONDS);
            } else if (t.carrier != null) {
                t.carrier.join(1000);
            }
        }
    }

    /**
     * A stretch with no step, and whether it is a hang yet. A thread that loops for good is one after
     * {@link #HANG_NANOS}. On a machine with more to do than processors a thread may take as long to get to its next step
     * without being stuck, having had a processor for a part of it only (loading and rewriting a class, say): so it
     * is given {@link #HANG_NANOS} of processor time, as long as it gets some, and {@link #MOST} times as long at most. So
     * long also has one that gets none in native code: it may wait for the disk, as while a library is loaded.
     */
    static final class Quiet {
        static final int MOST = 10;
        /** How often to see whether the threads are getting a processor, and what is too little to count. */
        static final long LOOK_NANOS = 2_000_000_000L;

        static final long LITTLE_NANOS = 10_000_000L;

        final long since;
        private long cpuAtFirst = -1;
        private long lookedAt;
        private long cpuThen;
        private boolean running = true;
        private boolean wasInNative;

        Quiet(long since) {
            this.since = since;
        }

        /**
         * @param cpu the processor time that the run's threads have had, in all, or -1 if it can't be told
         * @param inNative whether one of them is in native code now
         */
        boolean hung(long now, long cpu, boolean inNative) {
            long quiet = now - since;
            if (cpu < 0) {
                wasInNative |= inNative;
                return quiet >= (wasInNative ? MOST * HANG_NANOS : HANG_NANOS);
            }
            if (cpuAtFirst < 0) {
                cpuAtFirst = cpu;
                cpuThen = cpu;
                lookedAt = now;
            } else if (inNative) {
                running = true; // Or as good as: and once it is back, it has yet to show that it doesn't run.
                cpuThen = cpu;
                lookedAt = now;
            } else if (now - lookedAt >= LOOK_NANOS) {
                running = cpu - cpuThen >= LITTLE_NANOS;
                cpuThen = cpu;
                lookedAt = now;
            }
            // The first look comes a moment after the last step: close enough on an idle machine.
            return quiet >= HANG_NANOS
                    && (!running || cpu - cpuAtFirst >= HANG_NANOS - 2 * BLOCKED_NANOS || quiet >= MOST * HANG_NANOS);
        }
    }

    /** The native method that a thread of the run is in, or null. */
    private String inNativeCode() {
        for (ProgramThread t : new ArrayList<>(engine.threads)) {
            Thread c = t.carrier;
            if (t.done || c == null || c.getState() != Thread.State.RUNNABLE) {
                continue;
            }
            StackTraceElement[] stack = c.getStackTrace();
            if (stack.length > 0 && stack[0].isNativeMethod()) {
                return stack[0].getClassName() + "." + stack[0].getMethodName();
            }
        }
        return null;
    }

    /** The processor time the run's threads have had, or -1 if this JVM doesn't say. */
    private long cpuNanos() {
        java.lang.management.ThreadMXBean beans = java.lang.management.ManagementFactory.getThreadMXBean();
        if (!beans.isThreadCpuTimeSupported() || !beans.isThreadCpuTimeEnabled()) {
            return -1;
        }
        long sum = 0;
        for (ProgramThread t : engine.threads) {
            Thread c = t.carrier;
            if (!t.done && c != null) {
                sum += Math.max(0, beans.getThreadCpuTime(c.threadId())); // -1 for one that has just ended.
            }
        }
        return sum;
    }

    /** What the host says of a run that is taking long: where it is, and when it will end if it goes on so. */
    private String longRun() {
        long limit = engine.config.stepLimit();
        StringBuilder sb = new StringBuilder("determino: a run has gone on for "
                + noteAfterNanos / 1_000_000_000L + " s, for " + engine.steps + " of the " + limit
                + " steps it may take, and goes on");
        for (ProgramThread t : new ArrayList<>(engine.threads)) {
            Thread c = t.carrier;
            if (t.done || c == null || c.getState() != Thread.State.RUNNABLE) {
                continue;
            }
            Engine.Frames frames = engine.spi.frames;
            for (StackTraceElement f : c.getStackTrace()) {
                boolean jdks = f.getModuleName() != null; // Named modules' only: the program's classes are in none.
                if (!jdks && !frames.ours(f) && !frames.hidden(f) && f.getLineNumber() > 0) {
                    sb.append("; thread \"")
                            .append(t.name)
                            .append("\" is at ")
                            .append(frames.name(f.getClassName()))
                            .append('.')
                            .append(frames.method(f.getMethodName()))
                            .append(':')
                            .append(f.getLineNumber());
                    break;
                }
            }
            break; // One runs at a time.
        }
        return sb.append(". A loop that touches nothing shared takes a step in ")
                .append(SpinDetector.LOCAL_LOOPS_A_STEP)
                .append(" turns. stepLimit(n) ends a run sooner.")
                .toString();
    }

    /** What a hung run's exception says: each thread's state, and who stepped last. */
    private String hang() {
        StringBuilder sb = new StringBuilder("determino engine: no step for " + HANG_NANOS / 1_000_000_000L
                + " seconds or more, and no outcome; the run has been ended. Threads:");
        for (ProgramThread t : new ArrayList<>(engine.threads)) {
            sb.append("\n  ")
                    .append(t.name)
                    .append(' ')
                    .append(t.id)
                    .append(t.done ? " done" : " pending " + t.pending())
                    .append(t.guard != null ? " (guarded)" : "")
                    .append(" go=")
                    .append(t.go)
                    .append(" carrier ")
                    .append(t.carrier == null ? "none" : t.carrier.getState().toString());
            if (t.carrier != null && t.carrier.getState() == Thread.State.RUNNABLE) {
                String running = engine.spi.frames.running(t.carrier.getStackTrace());
                if (running != null) {
                    sb.append(": ").append(running);
                }
            }
        }
        String inNative = inNativeCode();
        if (inNative != null) {
            sb.append("\n  in native code: ").append(inNative);
        }
        Engine.Agent last = engine.last;
        return sb.append("\n  last to step: ")
                .append(last == null ? "-" : last.name)
                .append(", steps ")
                .append(engine.steps)
                .toString();
    }

    /**
     * Whether the run left nothing running: every thread that started has left its carrier, and the run didn't end
     * because the program's code ran somewhere it shouldn't. Asked once the host has waited for its threads.
     */
    private boolean leftNothing() {
        Outcome o = engine.outcome;
        if (o == null || o.kind() == Outcome.Kind.LOST_CONTROL) {
            return false;
        }
        for (ProgramThread t : new ArrayList<>(engine.threads)) {
            if (t.carrier == null) {
                continue; // Never ran.
            }
            if (t.ended != null ? t.ended.getCount() != 0 : t.carrier.isAlive()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether a thread of the run is blocked for real, outside anything the engine knows (a lock, queue or future of
     * the JDK's own, not brought inside): its carrier waits, and not for the baton. If so the run ends, saying where,
     * and the carrier is interrupted so that it can unwind. Called by the host while no step is being taken.
     */
    private boolean blockedOutside() {
        for (ProgramThread t : new ArrayList<>(engine.threads)) {
            Thread c = t.carrier;
            if (t.done || c == null || !c.isAlive()) {
                continue;
            }
            if (c instanceof Carrier idle && !idle.isCarrying(t)) {
                continue; // Not come to the thread yet: still in the wait it was taken from, on a busy machine.
            }
            long steps = engine.steps;
            Thread.State state = waitingFor(() -> LockSupport.getBlocker(c), c::getState, engine);
            if (state == null || engine.steps != steps) {
                continue;
            }
            Engine.Frames frames = engine.spi.frames;
            StringBuilder where = new StringBuilder();
            // The top frames, and below them the first of the program's: where to look, under deep code of the JDK's.
            int shown = 0;
            boolean more = true, reachedProgram = false;
            for (StackTraceElement f : c.getStackTrace()) {
                // The JDK's classes are all in modules, but sun.reflect.misc.Trampoline.
                boolean program = f.getModuleName() == null && !f.getClassName().startsWith("sun.");
                if (frames.ours(f) || shown == 8) {
                    more = false; // Of the JDK's code. The program may have called it through a hook.
                }
                if (!more && reachedProgram) {
                    break;
                }
                if (!frames.ours(f) && !frames.hidden(f) && (more || program)) {
                    reachedProgram |= program;
                    where.append(shown++ == 0 ? "" : " < ")
                            .append(frames.name(f.getClassName()))
                            .append('.')
                            .append(frames.method(f.getMethodName()));
                }
            }
            String holder = "";
            if (state == Thread.State.BLOCKED) {
                // The real monitor it waits for, and which of the run's threads holds it.
                java.lang.management.ThreadInfo info =
                        java.lang.management.ManagementFactory.getThreadMXBean().getThreadInfo(c.threadId());
                ProgramThread owner = info == null ? null : onCarrier(info.getLockOwnerId());
                if (owner == null) {
                    // Held by a thread of the host (another run reading the JDK's image, say), or already let go:
                    // the wait is the runtime's and will pass. A wait that doesn't is the hang guard's.
                    continue;
                }
                String lock = info.getLockName();
                int at = lock.indexOf('@'); // Its identity hash, the host's: with it, each run would end its own way.
                holder = ", waiting for the real monitor of a "
                        + frames.name(at < 0 ? lock : lock.substring(0, at))
                        + ", whose holder is thread " + owner.name;
            }
            engine.end(
                    Outcome.Kind.LOST_CONTROL,
                    "thread " + t.name + " is " + state + " outside the run's control, in " + where + holder
                            + " (something the program uses runs as the JDK's own code, uninstrumented: bring it inside)");
            if (c instanceof Carrier carrier) {
                carrier.interruptIfCarrying(t);
            } else {
                c.interrupt();
            }
            return true;
        }
        return false;
    }

    /**
     * What a thread waits in, if it is in a real wait for anything but {@code baton}; else null. What it waits for is
     * asked again after its state: a thread that was on its way to wait for the baton has come to it meanwhile, and its
     * wait is that one.
     */
    static Thread.State waitingFor(Supplier<Object> blocker, Supplier<Thread.State> state, Object baton) {
        if (blocker.get() == baton) {
            return null;
        }
        Thread.State in = state.get();
        boolean waits = in == Thread.State.WAITING || in == Thread.State.TIMED_WAITING || in == Thread.State.BLOCKED;
        return waits && blocker.get() != baton ? in : null;
    }

    /** The run's thread on the carrier with this id, or null if the id is none of the run's carriers. */
    private ProgramThread onCarrier(long id) {
        for (ProgramThread t : new ArrayList<>(engine.threads)) {
            if (!t.done && t.carrier != null && t.carrier.threadId() == id) {
                return t;
            }
        }
        return null;
    }
}
