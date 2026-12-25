package nz.rd.determino.interp.vm;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import nz.rd.determino.interp.cpu.Loc;

/** A thread of the program: its frames, and what it waits for. */
public final class GuestThread {
    public final int id;
    /** The same over every run of a program, whatever the order threads start in: from who started it, and as which. */
    public final int stableId;
    public Obj object;
    final List<Frame> frames = new ArrayList<>();
    /** The JDK's class whose initializer this thread runs as one step, with no stops inside ({@code Machine.inOneStep}); null: none. */
    Klass oneStep;
    /** The bytes its frames take, the most they may take (jit.StackUse), and: a StackOverflowError is being made. */
    long stackBytes;
    long stackLimit = Long.MAX_VALUE;
    boolean overflowing;
    boolean started;
    /** An array copy under way: its accesses (jit.CopyCode), how many are made, and what was loaded. */
    static final class Copy {
        final java.util.List<nz.rd.determino.interp.jit.CopyCode.Access> plan;
        final Object[] loaded;
        int at;

        Copy(java.util.List<nz.rd.determino.interp.jit.CopyCode.Access> plan, Object[] loaded) {
            this.plan = plan;
            this.loaded = loaded;
        }
    }

    Copy copy;

    /**
     * If its last step was Thread.yield or onSpinWait, or one it has made very often ({@link Laps#LONG}), which step of the run that
     * was; else 0. It is then offered after the others.
     */
    long letOthersGo;

    /** Where a thread stood as a step of its began: the place in the program, and all it could go by there ({@link Laps#seen}), or 0 for the place alone. */
    record Stood(Klass.Method method, int pc, long seen) {}

    /** How often it has begun a step at each place; up to {@link Laps#VERY_LONG}. */
    final java.util.Map<Stood, Integer> stoodAt = new java.util.HashMap<>();
    /** How often it came back to a place with everything there as it was, up to {@link Laps#LONG}: counted while some thread waits with a time limit. */
    final java.util.Map<Stood, Integer> laps = new java.util.HashMap<>();
    /** Where it has stood since somebody waits with a time limit, and up to which of all threads' news its laps are counted ({@link Laps}). */
    final java.util.Set<Stood> known = new java.util.HashSet<>();
    long lapsAfter;
    /** The largest numbers in the two: they are asked for at every step, and there can be thousands of places. */
    int mostStood;
    int mostLaps;

    /** Branches predicted on unfinished loads so far in this run. */
    int predicted;
    boolean ended;
    /** What the memory gave for all the thread had written when it ended. */
    long endStamp;
    boolean daemon;
    /** If set, the thread can't go on until this holds; it then does its instruction again. */
    BooleanSupplier blocker;
    String blockedOn;
    /** What kind of wait it is blocked in, as Thread.getState tells it; null where a real thread would count as running (I/O, a class's initialization). */
    Waits waits;

    /** The kinds of wait that Thread.getState tells apart from running. */
    enum Waits { MONITOR, WAIT, PARK, SLEEP }

    /**
     * What Thread.getState gives. A thread stays in its wait, to this, until it has gone on: one whose sleep has run
     * out but which has not had its turn is still asleep, as on a real machine. One that was notified or interrupted
     * in Object.wait, or whose wait ran out, and now needs the monitor back, is BLOCKED (the API's "reenter after
     * calling Object.wait").
     */
    String state() {
        if (!started) {
            return "NEW";
        }
        if (ended) {
            return "TERMINATED";
        }
        if (blocker == null || waits == null) {
            return "RUNNABLE";
        }
        boolean timed = deadline >= 0;
        return switch (waits) {
            case MONITOR -> "BLOCKED";
            case WAIT -> waitingOn != null && (notified || interrupted || timedOut) ? "BLOCKED" : timed ? "TIMED_WAITING" : "WAITING";
            case PARK -> timed ? "TIMED_WAITING" : "WAITING";
            case SLEEP -> "TIMED_WAITING";
        };
    }
    /** A virtual time (nanoseconds) at which the wait ends by itself, or -1. */
    long deadline = -1;
    /** Bytecodes it has run: its own time, as if each thread had a processor to itself. */
    long worked;
    /** When its wait with a time limit began: what each thread had run by then, and how many turns there had been. */
    java.util.Map<GuestThread, Long> workedThen = java.util.Map.of();
    long turnsThen;
    boolean timedOut;
    Ref pendingThrow;
    Ref uncaught;
    /** Its uncaught exception has been given to its handler. */
    boolean dispatched;
    /** Its next access that others can see has been scheduled; and: it reached one that has not. */
    /** What its next scheduled step touches, if it has stopped before one; and what the step it is doing touches. */
    nz.rd.determino.interp.sched.Sleep.Footprint next;
    nz.rd.determino.interp.sched.Sleep.Footprint doing;
    boolean granted;
    /** What the leave of the step in hand was asked for: it is spent only on that (Machine.onlyForWhatWasAsked). */
    nz.rd.determino.interp.sched.Sleep.Footprint grantedFor;
    boolean wantsGrant;
    /** Parking: the permit; to memory a word, as the monitor's. */
    boolean permit;
    final Loc.Cell permitWord = new Loc.Cell();
    final Loc.Cell lifeWord = new Loc.Cell();
    boolean interrupted;
    /** In Object.wait: the monitor, the count to take back, and whether a notify has come. */
    Monitor waitingOn;
    int waitCount;
    boolean notified;
    /** The dependency of a model's arguments on the way in, and of its result on the way out. */
    long callDep;
    /** Classes this thread has found initialized by another thread. */
    final java.util.Set<Klass> initsSeen = new java.util.HashSet<>();
    int allocations;
    /** The marks it has passed, in order: for those who look on; the program can't see them. */
    final List<String> passed = new ArrayList<>();
    /** Threads it has started, and Thread objects it has given their threadId. */
    int spawned;
    int named;

    GuestThread(int id, int stableId) {
        this.id = id;
        this.stableId = stableId;
    }

    Frame top() {
        return frames.get(frames.size() - 1);
    }

    /** Whether its Thread object is a virtual one, which lists of a JVM's threads leave out. */
    boolean virtual() {
        return object.klass.name.equals("java/lang/ThreadBuilders$BoundVirtualThread");
    }

    /** Alive, and not virtual. */
    boolean listed() {
        return alive() && !virtual();
    }

    boolean alive() {
        return started && !ended;
    }

    /** What a parked thread is blocked on (see {@link #blockedOn}). */
    static final String AN_UNPARK = "an unpark";

    /**
     * Whether it is in Object.wait with no notify yet, or parked, and can't go on: where the API lets a thread go on
     * for no reason (Object.wait: "spurious wakeups"; LockSupport.park: "returns for no reason").
     */
    boolean couldWakeForNoReason() {
        return alive() && blocker != null && !canRun() && (waitingOn != null ? !notified && waitingOn.waiters.contains(this) : AN_UNPARK.equals(blockedOn));
    }

    boolean canRun() {
        return alive() && (blocker == null || timedOut || blocker.getAsBoolean());
    }

    @Override
    public String toString() {
        return "T" + id;
    }
}
