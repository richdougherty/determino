package nz.rd.determino.internal.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * One thread's spin detection: what its steps have looked at and changed since its last pause, and the loops it is
 * in as their back-edges say ({@link Ctx#loop}, {@link Ctx#carried}, {@link Ctx#work}, {@link Ctx#counted}). A loop
 * whose turn looks at the same shared things as the turn before and changes nothing is waiting for one of them to
 * change: its back-edge becomes a pause ({@link ProgramThread#pause}). Also keeps the last few back-edges for the
 * report of a run that stalled ({@link StallReport}).
 */
final class SpinDetector {
    /** How many back-edges of loops that touch nothing shared go by between steps taken anyway. */
    static final int LOCAL_LOOPS_A_STEP = 1024;
    /** How many targets a turn's looks are kept for; past that, "anything". */
    private static final int MAX_LOOKED = 32;
    /** How many of a thread's loops' back-edges a report of a run that stalled shows. */
    private static final int EDGES = 6;
    /** What a step into code nobody sees inside conflicts with. */
    private static final Op MAY_CHANGE_ANYTHING = Op.use("", new Object());

    static final String ENTERED = "entered: its first turn (or the first since an outer loop came round)";
    static final String LOCAL = "working: its last turn touched nothing shared (local work)";
    static final String CHANGED = "working: its last turn changed something";
    static final String FIRST_QUIET = "working: its last turn changed nothing, but the one before did";
    static final String DIFFERENT =
            "working: its last two turns looked at different things, or loops inside it carried different values";
    static final String SPUN =
            "spinning: its last two turns looked at the same things and changed nothing (it stood aside)";
    static final String CARRIED = "working: the locals it carries moved on";
    static final String CARRIED_OVER =
            "working: it carries more values than are compared (Loops.carried), so it is never taken for a spin";
    static final String WORKS =
            "working: it calls code determino doesn't see inside (which may change anything), or a rule says it works";
    static final String INNER_WORK =
            "working: a loop inside it worked this turn (it calls code determino doesn't see inside, or a rule says it works)";

    private final ProgramThread thread;
    private final Engine engine;

    /** What its steps have touched since its last pause or loop back-edge, and whether any changed something. */
    private final Looked looked = new Looked();

    /** For {@link Loop#changes}: no count that {@link #changes} will have. */
    private static final long CHANGING = Long.MIN_VALUE / 2;

    private boolean changed, changedBefore;
    /**
     * The loops it is in, as far as their back-edges ({@link Ctx#loop}) say: innermost last. A back-edge of a loop
     * not here is a loop entered; one further out than the last closes those inside it, which were left.
     */
    private final List<Loop> loops = new ArrayList<>();
    /** Loops left, for the next loop entered: a loop inside a loop is entered each time round the outer one. */
    private final ArrayDeque<Loop> spareLoops = new ArrayDeque<>();
    /** How many steps it has taken that changed something (less those {@link Ctx#unchanged} took back). */
    private long changes, changesBefore;

    private int localLoops;
    /**
     * The values given for the next {@link #carried} back-edge; and for the last few loops to have such back-edges,
     * each one's site and the values at its last (the slot to reuse next after them).
     */
    private final Carried visit;

    private final Object[] visitSites;
    private final Carried[] lastVisits;
    private int nextVisit;
    /** The last few loops it went round, for a report of a run that stalled ({@link StallReport}). */
    private final Edge[] edges = new Edge[EDGES];
    /** The last step it took that changed something, for {@link #edges}. */
    private Op lastChange;
    /** Between {@link #counting} and {@link #counted}: the change count before, and what the steps since changed. */
    private boolean counting;

    /** While its pause step is taken: what it looked at, again, and not a read of its own. */
    private boolean pausing;

    private long countFrom;
    private final List<Object> countTargets = new ArrayList<>();

    SpinDetector(ProgramThread thread, Engine engine) {
        this.thread = thread;
        this.engine = engine;
        Engine.Loops limits = engine.config.loops();
        this.visit = new Carried(limits.carried());
        this.visitSites = new Object[limits.depth()];
        this.lastVisits = new Carried[limits.depth()];
    }

    /** Whether a step since its last pause or back-edge changed something. */
    boolean changed() {
        return changed;
    }

    /** {@code op}, a pause, as a step that also uses everything the thread looked at, and {@link SpinTurn#SPINNING}. */
    Op lookedAt(Op op) {
        Op aside = op.using(SpinTurn.SPINNING);
        for (int i = 0; i < looked.size(); i++) {
            aside = aside.using(looked.get(i));
        }
        return aside;
    }

    /** A use of everything the thread looked at since its last pause or back-edge. */
    Op looks() {
        Op op = Op.local("");
        for (int i = 0; i < looked.size(); i++) {
            op = op.using(looked.get(i));
        }
        return op;
    }

    /** Whether the step being taken is the thread's pause: what it uses it looked at before, and is no read of its own. */
    void pausing(boolean on) {
        pausing = on;
    }

    /** At a pause: what it looked at, and what each loop's iteration so far looked at, starts again. */
    void forget() {
        looked.clear();
        for (Loop l : loops) {
            l.looked.clear();
            l.span.clear();
            l.changes = changes;
            l.innerWork = false;
            l.visible = false;
        }
        changed = false;
    }

    /**
     * The loop at {@code site} among those it is in, closing any inside it; null (and none closed) if it isn't in it. But one
     * that a rule says spins stays, if it is another method's: that method may have called this one's, not the other way
     * round, where this one was called before too.
     */
    private Loop in(Object site) {
        for (int i = loops.size() - 1; i >= 0; i--) {
            if (loops.get(i).site.equals(site)) {
                for (int inside = loops.size() - 1; inside > i; inside--) {
                    if (!loops.get(inside).forced || method(loops.get(inside).site).equals(method(site))) {
                        spareLoops.push(loops.remove(inside));
                    }
                }
                return loops.get(i);
            }
        }
        return null;
    }

    /** The method a loop is in, as a rule names it. */
    private static String method(Object site) {
        String rule = site instanceof Engine.LoopSite named ? named.rule() : site.toString();
        int end = rule.lastIndexOf('[');
        return end < 0 ? rule : rule.substring(0, end);
    }

    /** See {@link Ctx#loop} and, {@code forced}, {@link Ctx#spin}; {@code how} names the hook for the stall report. */
    void loop(Object site, boolean forced, String how) {
        boolean shared = !looked.isEmpty();
        Loop l = in(site);
        Engine.Loops limits = engine.config.loops();
        if (l == null) {
            // Entered (or come back to after leaving it for an outer loop's next turn): what its first turn
            // looks at starts here.
            if (loops.size() == limits.depth()) {
                spareLoops.push(loops.remove(0));
            }
            Loop entered = spareLoops.isEmpty() ? new Loop(limits.carried()) : spareLoops.pop();
            entered.enter(site, changes);
            entered.forced = forced;
            loops.add(entered);
            edge(site, how, ENTERED, null, null);
        } else if (!l.looked.isEmpty()) {
            // An aggressive loop's changes count only if another thread could see them: code nobody sees inside,
            // or a location it changed that another thread has touched since the loop began.
            boolean moved = changes != l.changes && (!l.aggressive || l.visible || l.seen);
            if ((moved || l.innerWork) && !forced) {
                l.lastLooked = null;
                edge(site, how, moved ? CHANGED : INNER_WORK, moved ? lastChange : null, null);
            } else if (l.lastLooked != null
                    && l.looked.same(l.lastLooked)
                    && (forced || l.aggressive || l.span.same(l.lastSpan))) {
                // The second iteration in a row to do nothing but look at the same things (and any loop inside
                // it to carry the same values round): it is waiting for one of them to change, as surely as if
                // it had said so. Whatever loops it went through inside on the way.
                edge(site, how, SPUN, null, null);
                looked.set(l.looked);
                changed = false;
                thread.pause(Op.local("spin").at(site.toString()));
                return;
            } else {
                edge(site, how, l.lastLooked == null ? FIRST_QUIET : DIFFERENT, null, null);
                l.lastLooked = new Looked(l.looked);
                l.lastSpan.set(l.span);
            }
            l.looked.clear();
            l.span.clear();
            l.changes = changes;
            l.innerWork = false;
            l.visible = false;
        } else {
            edge(site, how, LOCAL, null, null);
        }
        if (shared) {
            looked.clear();
            changed = false;
        } else if (++localLoops % LOCAL_LOOPS_A_STEP == 0) {
            // Nothing shared since the last back-edge. Now and then a step all the same, so that a loop of
            // local work can be preempted where runs are fair, and one that never ends reaches the step limit.
            thread.step(Op.local("loop").at(site.toString()));
        }
    }

    /** See {@link Ctx#work}. */
    void work(Object site) {
        edge(site, "work", WORKS, null, null);
        // A loop that works makes the turn of every loop it is inside work too: what it does may be what the
        // outer loop waits on, and a rule that says it works must hold however deep it is.
        for (Loop l : loops) {
            l.innerWork = true;
        }
        working(site);
    }

    /** See {@link Ctx#counting}. */
    void counting() {
        counting = true;
        countFrom = changes;
        countTargets.clear();
    }

    /** See {@link Ctx#counted}. */
    void counted(Object site) {
        boolean was = counting;
        counting = false;
        long delta = changes - countFrom;
        if (!was || delta <= 0 || countTargets.isEmpty() || countTargets.contains(Op.ANYTHING) || loops.isEmpty()) {
            return;
        }
        int at = loops.size() - 1;
        while (site != null && at >= 0 && !loops.get(at).site.equals(site)) {
            at--;
        }
        if (site == null) {
            at = 0; // A count in no loop of its method: for every loop the thread is in, each watching for reads.
        } else if (at < 0) {
            return; // Not a loop it is following (past the depth): the count is a change.
        }
        for (int i = at; i < loops.size(); i++) {
            Loop l = loops.get(i);
            for (Object target : countTargets) {
                if (!l.counters.contains(target)) {
                    l.counters.add(target);
                }
                engine.watched.add(target);
            }
            // No change for it, unless another thread has seen the count since it began, or this thread read it
            // itself. A loop outside it may read the count after it, and sees the change.
            if (!l.exposed) {
                l.changes += delta;
            }
        }
    }

    /**
     * Notes what {@code taken} touched of what loops count or change unseen ({@link Loop#counters},
     * {@link Loop#written}): another thread's touch of one exposes it; so does this thread's own read of a count
     * outside the step that counts it.
     */
    private void expose(Op taken) {
        int touches = taken.touchCount();
        for (int i = 0; i < touches; i++) {
            Object target = taken.touchTarget(i);
            if (target != Op.ANYTHING && !engine.watched.contains(target)) {
                continue;
            }
            for (ProgramThread u : engine.unfinished) {
                for (Loop l : u.spins.loops) {
                    if (u != thread && l.watches(target)) {
                        l.seen = true;
                        l.exposed = true;
                    } else if (u == thread
                            && !counting
                            && !pausing
                            && !thread.inStandAside
                            && !taken.touchChanges(i)
                            && (target == Op.ANYTHING ? !l.counters.isEmpty() : l.counters.contains(target))) {
                        l.exposed = true;
                    }
                }
            }
        }
    }

    private void working(Object site) {
        if (++localLoops % LOCAL_LOOPS_A_STEP == 0) {
            thread.step(Op.local("loop").at(site.toString()));
        }
    }

    /** Notes a back-edge at {@code site} in {@link #edges}: the most recent first. */
    private void edge(Object site, String how, String verdict, Op change, Carried values) {
        int at = edges.length - 1;
        for (int i = 0; i < edges.length; i++) {
            if (edges[i] == null || edges[i].site.equals(site)) {
                at = i;
                break;
            }
        }
        Edge e = edges[at];
        if (e == null || !e.site.equals(site)) {
            e = new Edge();
            e.site = site;
        }
        System.arraycopy(edges, 0, edges, 1, at);
        edges[0] = e;
        e.how = how;
        e.verdict = verdict;
        e.change = change;
        e.values = values;
        e.turns++;
        e.step = engine.steps; // The run's, as the report counts back from its end.
    }

    /** The last few loops it went round, the most recent first; null past the last. */
    Edge[] edges() {
        return edges;
    }

    /** See {@link Ctx#carry(long)}. */
    void carry(long bits) {
        visit.bits(bits);
    }

    /** See {@link Ctx#carry(Object)}. */
    void carry(Object value) {
        visit.ref(value);
    }

    /** See {@link Ctx#carried}. */
    void carried(Object site) {
        if (site == null) {
            visit.clear();
            return;
        }
        for (Loop l : loops) {
            l.span.add(visit);
            l.span.ref(site);
        }
        int slot = -1;
        for (int i = 0; i < visitSites.length && slot < 0; i++) {
            if (site.equals(visitSites[i])) {
                slot = i;
            }
        }
        if (slot < 0) {
            slot = nextVisit;
            nextVisit = (nextVisit + 1) % visitSites.length;
            visitSites[slot] = site;
            if (lastVisits[slot] == null) {
                lastVisits[slot] = new Carried(engine.config.loops().carried());
            }
            lastVisits[slot].clear();
            lastVisits[slot].ref(thread); // Nothing the program carries: no match the first time.
        }
        Carried lastVisit = lastVisits[slot];
        if (visit.sameWhole(lastVisit)) {
            // Round to where it was at its last back-edge: as a loop that only looks, if it only looked.
            visit.clear();
            loop(site, false, "loop");
            return;
        }
        lastVisit.set(visit);
        visit.clear();
        for (Loop l : loops) {
            if (l.site.equals(site)) {
                l.lastLooked = null; // It moved on since.
            }
        }
        edge(site, "carried", lastVisit.over() ? CARRIED_OVER : CARRIED, null, lastVisit);
        working(site);
    }

    /** See {@link Ctx#unchanged}. */
    void unchanged() {
        changed = changedBefore;
        changes = changesBefore;
    }

    /** See {@link Ctx#onlyOrdered}. */
    void onlyOrdered() {
        unchanged();
        lookedAtNothing();
    }

    /** The step just taken looked at nothing that a loop might wait for. */
    private void lookedAtNothing() {
        looked.back();
        for (Loop l : loops) {
            l.looked.back();
        }
    }

    /** See {@link Ctx#tookLock}: {@link #changes}, twice, and one if something had {@link #changed} before. */
    long tookLock() {
        lookedAtNothing();
        return 2 * changes + (changedBefore ? 1 : 0);
    }

    /** See {@link Ctx#letLockGo}. */
    void letLockGo(long took) {
        lookedAtNothing();
        if (changes != took / 2 + 1) {
            return; // Something changed under the lock.
        }
        changes = took / 2 - 1;
        changed = took % 2 != 0;
        for (Loop l : loops) {
            if (l.changes > changes) {
                l.changes = CHANGING; // Its turn began under the lock: the count will be there again, for another change.
            }
        }
    }

    /** Notes the step the thread has just taken: what it looked at, and whether it changed something. */
    void stepped(Op taken) {
        changedBefore = changed;
        changesBefore = changes;
        looked.mark();
        for (Loop l : loops) {
            l.looked.mark();
        }
        if (taken.target() != null) {
            // A step into code nobody sees inside may have changed anything: no loop around it only looks.
            if (taken.changesAnything() || taken.conflicts(MAY_CHANGE_ANYTHING)) {
                changed = true;
                changes++;
                lastChange = taken;
                noteChanges(taken);
            }
            if (!engine.watched.isEmpty()) {
                expose(taken);
            }
            touched(looked, taken);
            for (Loop l : loops) {
                touched(l.looked, taken);
            }
        }
    }

    /** For {@link #counted} and aggressive loops: what a change {@code taken} made. */
    private void noteChanges(Op taken) {
        boolean anything = taken.conflicts(MAY_CHANGE_ANYTHING);
        int touches = taken.touchCount();
        for (int i = 0; i < touches; i++) {
            if (!taken.touchChanges(i)) {
                continue;
            }
            Object touched = taken.touchTarget(i);
            // Locations, monitors and the like are named by strings; other targets are the machine's own
            // bookkeeping (memory's order, a store buffer), changed with them.
            Object target = touched == Op.ANYTHING || anything
                    ? Op.ANYTHING
                    : touched instanceof String ? touched : null;
            if (target == null) {
                continue;
            }
            if (counting && !countTargets.contains(target)) {
                countTargets.add(target);
            }
            for (Loop l : loops) {
                if (!l.aggressive) {
                    continue;
                }
                if (target == Op.ANYTHING) {
                    l.visible = true;
                } else if (!l.written.contains(target)) {
                    l.written.add(target);
                    engine.watched.add(target);
                }
            }
        }
        if (anything && counting && !countTargets.contains(Op.ANYTHING)) {
            countTargets.add(Op.ANYTHING);
        }
    }

    /**
     * Adds what {@code op} touches to {@code looked}, up to {@link #MAX_LOOKED}. Past that it is "anything" that a pause
     * waits for, and two turns still are the same only if what else they looked at was.
     */
    private static void touched(Looked looked, Op op) {
        int touches = op.touchCount();
        if (looked.size() >= MAX_LOOKED) {
            looked.add(Op.ANYTHING);
            for (int i = 0; i < touches; i++) {
                looked.beyond(op.touchTarget(i));
            }
        } else {
            for (int i = 0; i < touches; i++) {
                looked.add(op.touchTarget(i));
            }
            if (looked.size() > MAX_LOOKED) {
                looked.add(Op.ANYTHING); // Several at once took it past the count the next step would have added it at.
            }
        }
    }

    /**
     * A loop a thread is in ({@link Ctx#loop}): what its iteration so far has looked at, and the values loops inside it
     * carried round ({@link Ctx#carried}); the thread's change count when it began; what the iteration before looked
     * at and carried, if that one changed nothing.
     */
    private static final class Loop {
        Object site;
        final Looked looked = new Looked();
        final Carried span, lastSpan;
        long changes;
        Looked lastLooked;
        /** A loop inside it was work ({@link Ctx#work}) this turn: so is this turn. */
        boolean innerWork;
        /** A rule says it spins ({@link Ctx#spin}). */
        boolean forced;
        /** Detection is aggressive here ({@link Engine.LoopSite#aggressive}). */
        boolean aggressive;
        /** For an aggressive loop: this turn changed something any thread may see (code nobody sees inside). */
        boolean visible;
        /**
         * Locations it only counted on ({@link Ctx#counted}), and, if aggressive, those it changed: while no other
         * thread has touched one since the loop began ({@link #seen}), changing them is no change to anyone. A count
         * is also {@link #exposed} once the thread reads it itself, other than to count.
         */
        final List<Object> counters = new ArrayList<>(), written = new ArrayList<>();

        boolean seen, exposed;

        Loop(int carried) {
            span = new Carried(carried);
            lastSpan = new Carried(carried);
        }

        void enter(Object site, long changes) {
            this.site = site;
            this.changes = changes;
            looked.clear();
            span.clear();
            lastSpan.clear();
            lastLooked = null;
            innerWork = false;
            aggressive = site instanceof Engine.LoopSite named && named.aggressive();
            visible = false;
            counters.clear();
            written.clear();
            seen = false;
            exposed = false;
        }

        /** Whether it watches {@code target} ({@link #counters}, {@link #written}); for {@link Op#ANYTHING}, whether it watches any. */
        boolean watches(Object target) {
            return target == Op.ANYTHING
                    ? !counters.isEmpty() || !written.isEmpty()
                    : counters.contains(target) || written.contains(target);
        }
    }

    /** A loop's back-edge, as the report of a run that stalled shows it ({@link #edges}). */
    static final class Edge {
        Object site;
        /** Which hook it came by: {@code loop}, {@code carried}, {@code work}, or a rule's {@code spin}. */
        String how;

        String verdict;
        /** For {@link #CHANGED}: the step that changed something. */
        Op change;
        /** For {@link #CARRIED}: the values carried. */
        Carried values;

        /** How many back-edges it has had; the run's step count ({@link Engine#steps}) at the last. */
        long turns, step;
    }
}
