package nz.rd.determino.interp.vm;

import java.util.List;
import nz.rd.determino.interp.World;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.sched.Sleep;
import nz.rd.determino.interp.sched.Sleep.Footprint;

/**
 * What can happen to a running machine that is no step of the program's or of its processor's: the power fails, the
 * collector runs, time passes although threads could still run, somebody sets the clock. Each is offered to the
 * scheduler beside the threads' steps, so it is one more choice of the run's and is replayed like any other. Which are
 * offered at all is the {@link World}'s.
 *
 * <p>Each event has a rule for when it is offered, so that a search does not meet the same event at every point
 * (a script may name any point, so with one, and for a run made again, they are offered at each: Machine.everyOffer).
 * The rules have one form: an event is offered again only after a step that it does not commute with. Offered at a
 * point and not taken, it would, after steps it commutes with, give the state it would have given there.
 * <ul>
 * <li><b>Power fails</b>: after a step that changed the file system (what is seen, stored, or waiting to be stored) or told the
 * outside something,
 * and once at the very start and at the run's end. What a failure leaves is the disk and the clock; everything else
 * is lost, so two failures with the same file system between them differ in nothing that lasts. (What the program
 * printed before it differs; printing is not taken to last.) Its footprint is everything.
 * <li><b>A collection</b>: when the set of weak references it would clear is not empty and has changed, or the last
 * step read or wrote a reference's referent or a reference queue's head. A collection and a step commute unless the
 * step changes what can be reached (then the set changes, or stays empty) or looks at a referent or a queue. So that
 * a thread running alone can be collected under, every such access is a step the scheduler sees. Its footprint is everything.
 * <li><b>Time passes</b> to the first deadline, and that wait ends: whenever a thread waits with a deadline. It
 * touches the clock and the waiting thread; every reading of a clock is a step that touches the clock; so sleep sets
 * can tell what it commutes with. (Left out: other threads' later deadlines are counted from a clock that this moved.)
 * <li><b>The wall clock is set</b> forward or back: whenever one of the world's number is left. It touches the clock.
 * <li><b>The disk refuses the next write-out</b> of a file's content, and <b>the disk is full</b> from now on: each
 * after a step that changed the file system, and once at the very start, as a power failure is. Until the next
 * write-out, or the next write that makes a file longer, either commutes with everything; so it is the choice of
 * which of those is hit. What the program is then told is the file system's to say. Their footprint is everything.
 * </ul>
 */
final class Events {
    /** The power failed. What the file system keeps has been chosen; the machine is over. */
    static final class PowerFailure extends RuntimeException {
        PowerFailure() {
            super(null, null, false, false);
        }
    }

    private static final long CLOCK = -42;
    static final Footprint READS_CLOCK = Footprint.of(CLOCK, 0, true);

    private final Machine vm;
    private long fileChangesSeen = -1;
    private long refusalChangesSeen = -1;
    private long fullChangesSeen = -1;
    private int refusals;
    private boolean full;
    int powerFailures;
    private int jumps;
    /** How many times a thread has gone on from a wait or a park for no reason. */
    private int wakes;
    private List<Obj> clearableSeen = List.of();
    private boolean referentTouched;

    Events(Machine vm) {
        this.vm = vm;
    }

    private World world() {
        return vm.world;
    }

    /** Whether the scheduler must look in on a thread that runs alone. */
    boolean on() {
        return world().eventful();
    }

    /**
     * A reading of a clock: a step that the scheduler sees, when the clock can be moved under the program. Otherwise
     * an access to the clock as a place, since each reading moves it on: a step only where threads race to read it.
     */
    boolean readsClock(GuestThread t) {
        return world().slow() || world().clockJumps() > 0 ? vm.visible(t, READS_CLOCK) : vm.mayReadClock(t);
    }

    /** Whether an access is to a referent that a collection may clear at any point: then it is a step the scheduler sees. */
    boolean watches(Loc.Holder holder, int index) {
        if (!world().collections() || !(holder instanceof Obj o)) {
            return false;
        }
        // A reference's referent, or the head of a queue that a collection hands references to.
        if ((vm.collector.tracks(o) && index == vm.collector.referentSlot()) || (o.klass.name.equals("java/lang/ref/ReferenceQueue") && index == o.klass.field("head").slot)) {
            referentTouched = true;
            return true;
        }
        return false;
    }

    void offer(Sleep sleep, List<Long> actors, List<Footprint> footprints, List<Runnable> steps) {
        World w = world();
        vm.collector.enqueue();
        if (!vm.chooser.isOpen()) {
            return; // outside the stretch a program marked for the search, nothing but the program happens
        }
        if (powerFailures < w.powerFailures() && (vm.everyOffer || lasting() != fileChangesSeen)) {
            fileChangesSeen = lasting();
            add(sleep, actors, footprints, steps, 3L << 58, Footprint.ALL, this::powerFails);
        }
        if (refusals < w.failedWrites() && (vm.everyOffer || vm.os.files.changes != refusalChangesSeen)) {
            refusalChangesSeen = vm.os.files.changes;
            add(sleep, actors, footprints, steps, 7L << 58, Footprint.ALL, () -> {
                refusals++;
                vm.os.files.failNextWriteOut();
                refusalChangesSeen = vm.os.files.changes;
            });
        }
        if (w.fullDisk() && !full && (vm.everyOffer || vm.os.files.changes != fullChangesSeen)) {
            fullChangesSeen = vm.os.files.changes;
            add(sleep, actors, footprints, steps, 8L << 58, Footprint.ALL, () -> {
                full = true;
                vm.os.files.fill();
            });
        }
        if (w.collections()) {
            List<Obj> clearable = vm.collector.clearable();
            if (!clearable.isEmpty() && (vm.everyOffer || referentTouched || !clearable.equals(clearableSeen))) {
                add(sleep, actors, footprints, steps, 4L << 58, Footprint.ALL, vm.collector::collect);
            }
            clearableSeen = clearable;
            referentTouched = false;
        }
        if (w.slow()) {
            GuestThread first = null;
            for (GuestThread t : vm.threads) {
                if (t.alive() && t.deadline >= 0 && !t.canRun() && (first == null || t.deadline < first.deadline)) {
                    first = t;
                }
            }
            if (first != null) {
                GuestThread waiter = first;
                add(sleep, actors, footprints, steps, (5L << 58) | waiter.id, READS_CLOCK.by(waiter.id, true), () -> {
                    vm.os.clock.advanceTo(waiter.deadline);
                    waiter.timedOut = true;
                });
            }
        }
        if (wakes < w.wakes()) {
            for (GuestThread t : vm.threads) {
                if (t.couldWakeForNoReason()) {
                    // As a time limit running out, but no time passes. It touches the thread alone; said to touch
                    // everything until that is argued, which costs runs and loses none.
                    add(sleep, actors, footprints, steps, (1L << 58) | t.id, Footprint.ALL, () -> {
                        wakes++;
                        t.timedOut = true;
                    });
                }
            }
        }
        if (jumps < w.clockJumps()) {
            for (int back = 0; back < 2; back++) {
                long by = back == 0 ? w.jumpMillis() : -w.jumpMillis();
                add(sleep, actors, footprints, steps, (6L << 58) | back, READS_CLOCK, () -> {
                    jumps++;
                    vm.os.clock.setWallBy(by);
                });
            }
        }
    }

    private static void add(Sleep sleep, List<Long> actors, List<Footprint> footprints, List<Runnable> steps, long actor, Footprint f, Runnable step) {
        if (sleep == null || !sleep.asleep(actor)) {
            actors.add(actor);
            footprints.add(f);
            steps.add(step);
        }
    }

    /**
     * Time passes also while every thread that can go on goes round ({@link Laps}): they may be waiting,
     * awake, for one that sleeps. Offered as a step after theirs, as they may also be at work, and what is offered first
     * is what a run does if nobody says otherwise. If they go on so for long ({@link Laps#LONG}) it is
     * offered before theirs: a run that takes what is offered first would else go round with them. It is offered and not done, so nothing is lost if they weren't waiting. Without
     * it a thread that spins until a sleeping one has done its work was told to have no end.
     */
    void offerTime(Sleep sleep, List<Long> actors, List<Footprint> footprints, List<Runnable> steps, boolean beforeTheirs) {
        GuestThread first = firstToWake();
        if (first != null && !someTimeLimit) {
            laps.begin(vm.threads);
        }
        someTimeLimit = first != null;
        if (first != null && !world().slow() && timeMayPass(first) == (beforeTheirs ? 2 : 1)) { // where time may pass at any point it is offered already
            boolean beforeItsEnd = !laps.allGoRound(vm.threads, Laps.ROUND, false) && !Laps.outlasted(first, vm);
            add(sleep, actors, footprints, steps, (5L << 58) | first.id, Footprint.ALL, () -> {
                counted |= beforeItsEnd;
                laps.begin(vm.threads);
                vm.timePasses();
            });
        }
    }

    private GuestThread firstToWake() {
        GuestThread first = null;
        for (GuestThread t : vm.threads) {
            if (t.alive() && t.deadline >= 0 && !t.canRun() && (first == null || t.deadline < first.deadline)) {
                first = t;
            }
        }
        return first;
    }

    /** Whether the first wait may end now though threads can go on: 0 if not, 1 if so, 2 if it is time that it did. For the state's digest too. */
    int timeMayPass() {
        GuestThread first = firstToWake();
        return first == null ? 0 : timeMayPass(first);
    }

    private int timeMayPass(GuestThread first) {
        if (!vm.mem.pending().isEmpty()) {
            return 0; // a store on its way lands before any wait with a time limit is over
        }
        boolean longEnough = vm.turns - first.turnsThen >= (counted ? 0 : vm.countingTurns) || Laps.outlasted(first, vm);
        return !laps.allGoRound(vm.threads, Laps.ROUND, longEnough) ? 0 : laps.allGoRound(vm.threads, Laps.LONG, longEnough) ? 2 : 1;
    }

    final Laps laps = new Laps();
    /** Whether time has passed beside a thread that only counted, before its work had lasted as long as the wait. */
    private boolean counted;

    /** Whether, at the last step that was offered, a thread waited with a time limit. */
    boolean someTimeLimit;

    /** With nothing left to happen: the power may still fail after the program's last change to the file system. */
    void atTheEnd() {
        if (powerFailures < world().powerFailures() && lasting() != fileChangesSeen) {
            fileChangesSeen = lasting();
            if (vm.chooser.choose("power fails at the end", 2) == 1) {
                powerFails();
            }
        }
    }

    /** A count that moves whenever what outlasts a power failure does: the file system, and what the outside was told. */
    private long lasting() {
        return vm.os.files.changes + ((long) vm.os.told.size() << 40);
    }

    private void powerFails() {
        int states = vm.os.files.crashChoices();
        vm.os.files.crash(states == 1 ? 0 : vm.chooser.choose("crash", states));
        throw new PowerFailure();
    }
}
