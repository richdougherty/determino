package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/**
 * What an agent is about to do, declared before it does it: the label of its next step. Everything that needs to
 * know where a run is (reduction, scripts, shrinking's descriptions, reports) reads this, not a stack.
 *
 * <p>An op <em>uses</em> or <em>changes</em> its targets (usually one, or none). Two ops conflict when they have a
 * target in common and at least one changes it: the order of two steps that don't conflict can't matter, and
 * neither can change whether the other can be taken. A target is a name that means the same thing in every run
 * of the program (compared with {@code equals}), never an object of one run: a search carries ops from one run to
 * the next.
 *
 * <p>A step that touches several things says so with {@link #using} and {@link #changing}: a timed wait for a
 * lock changes the lock and uses the clock; a wait for a condition over several fields uses each of them. The
 * alternative, {@link #ANYTHING}, conflicts with every step that has a target, and a search can then drop nothing
 * that happens while such a step waits.
 *
 * @param target the first thing touched, which is what the step is described by; null if it touches nothing
 * @param site where in the program, for people and scripts (e.g. {@code "Pool.release:42"}); may be null
 * @param also what else it touches; empty for nearly every op
 */
public record Op(String what, Object target, boolean changes, String site, List<Touch> also) {
    /**
     * A target that goes without saying when a step is described: a store's buffer, which every store and every
     * store reaching memory changes.
     */
    public record Unsaid(String name) {
        @Override
        public String toString() {
            return name;
        }
    }

    /**
     * A target that only orders steps for the search, and holds no value a thread reads (which way writes reached
     * memory, say). Two steps that touch it don't commute, but a step that changes it changes nothing a spinning thread
     * looked at, so it doesn't wake one ({@link #disturbs}). Equal only to itself.
     */
    public static final class Ordering {
        private final String name;

        public Ordering(String name) {
            this.name = name;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /** One more thing a step touches. */
    public record Touch(Object target, boolean changes) {}

    /** The clock: sleeping and reading the time use it, a tick changes it. */
    public static final Object TIME = sentinel("time");

    /** The target of a step that may touch anything (a call into code nobody sees inside): it conflicts with every op that has a target. */
    public static final Object ANYTHING = sentinel("anything");

    /**
     * A target equal only to itself, printed as {@code name}: a program's own target that happens to have the same
     * name is a different target.
     */
    static Object sentinel(String name) {
        return new Object() {
            @Override
            public String toString() {
                return name;
            }
        };
    }

    /** An op that touches at most {@code target}, and nothing else. */
    public Op(String what, Object target, boolean changes, String site) {
        this(what, target, changes, site, List.of());
    }

    /** A step that reads {@code target} without changing it: it conflicts only with a step that changes it. */
    public static Op use(String what, Object target) {
        return new Op(what, target, false, null);
    }

    /** A step that changes {@code target}: it conflicts with every step that touches it. */
    public static Op change(String what, Object target) {
        return new Op(what, target, true, null);
    }

    /** A step that touches nothing shared. */
    public static Op local(String what) {
        return new Op(what, null, false, null);
    }

    /** A step that uses each of {@code targets} (none: a local step). */
    public static Op useAll(String what, Collection<?> targets) {
        Op op = local(what);
        for (Object t : targets) {
            op = op.using(t);
        }
        return op;
    }

    /** This op, at {@code site} in the program. */
    public Op at(String site) {
        return new Op(what, target, changes, site, also);
    }

    /** This op, also using {@code other}. */
    public Op using(Object other) {
        return touching(other, false);
    }

    /** This op, also changing {@code other}. */
    public Op changing(Object other) {
        return touching(other, true);
    }

    /** This op, also touching everything {@code other} touches, as {@code other} does. */
    public Op and(Op other) {
        Op op = this;
        if (other.target != null) {
            op = op.touching(other.target, other.changes);
            for (Touch t : other.also) {
                op = op.touching(t.target, t.changes);
            }
        }
        return op;
    }

    private Op touching(Object other, boolean change) {
        if (other == null) {
            return this;
        }
        if (target == null) {
            return new Op(what, other, change, site, also);
        }
        if (target.equals(other)) {
            return change && !changes ? new Op(what, target, true, site, also) : this;
        }
        // The touches as they will be, built once: no list to copy out of.
        int n = also.size();
        Touch[] more = new Touch[n + 1];
        boolean found = false;
        int at = 0;
        for (int i = 0; i < n; i++) {
            Touch t = also.get(i);
            if (t.target.equals(other)) {
                found = true;
                more[at++] = change && !t.changes ? new Touch(other, true) : t;
            } else {
                more[at++] = t;
            }
        }
        if (found) {
            more = Arrays.copyOf(more, n);
        } else {
            more[n] = new Touch(other, change);
        }
        return new Op(what, target, changes, site, List.of(more));
    }

    /** Whether the step touches nothing shared: nothing can race with it. */
    public boolean isLocal() {
        return target == null;
    }

    /**
     * Whether the step changes anything shared: its target, or anything in {@link #also}, even with no target (an op
     * the public constructor can make, though no factory here does). An {@link Ordering} holds no value a thread
     * reads, so a loop whose steps only take their places in one still only looks.
     */
    public boolean changesAnything() {
        if (target != null && changes && !(target instanceof Ordering)) {
            return true;
        }
        for (int i = 0, n = also.size(); i < n; i++) {
            if (also.get(i).changes() && !(also.get(i).target() instanceof Ordering)) {
                return true;
            }
        }
        return false;
    }

    /** How many things the step touches: the first target, then {@link #also}. 0 for a local step. */
    public int touchCount() {
        return target == null ? 0 : 1 + also.size();
    }

    /** Whether the step touches {@code thing}, by that name. */
    boolean touches(Object thing) {
        for (int i = 0, n = touchCount(); i < n; i++) {
            if (touchTarget(i).equals(thing)) {
                return true;
            }
        }
        return false;
    }

    /** What the {@code i}th touch (by {@link #touchCount()}'s order) is of. */
    public Object touchTarget(int i) {
        return i == 0 ? target : also.get(i - 1).target;
    }

    /** Whether the {@code i}th touch changes its target. */
    public boolean touchChanges(int i) {
        return i == 0 ? changes : also.get(i - 1).changes;
    }

    /** Everything the step touches, the first target first. */
    public List<Touch> touches() {
        if (target == null) {
            return List.of();
        }
        if (also.isEmpty()) {
            return List.of(new Touch(target, changes));
        }
        List<Touch> all = new ArrayList<>(also.size() + 1);
        all.add(new Touch(target, changes));
        all.addAll(also);
        return all;
    }

    public boolean conflicts(Op other) {
        if (target == null || other.target == null) {
            return false;
        }
        int a = touchCount(), b = other.touchCount();
        for (int i = 0; i < a; i++) {
            for (int j = 0; j < b; j++) {
                if (conflict(touchTarget(i), touchChanges(i), other.touchTarget(j), other.touchChanges(j))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether this step may change something a thread that stood aside after {@code looked} looked at: as
     * {@link #conflicts}, but an {@link Ordering} carries no value, so touching one is no change to what it saw.
     */
    boolean disturbs(Op looked) {
        if (target == null || looked.target == null) {
            return false;
        }
        int a = touchCount(), b = looked.touchCount();
        for (int i = 0; i < a; i++) {
            Object mine = touchTarget(i);
            if (mine instanceof Ordering) {
                continue;
            }
            for (int j = 0; j < b; j++) {
                if (conflict(mine, touchChanges(i), looked.touchTarget(j), looked.touchChanges(j))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean conflict(Object a, boolean aChanges, Object b, boolean bChanges) {
        return a == ANYTHING || b == ANYTHING || (a.equals(b) && (aChanges || bChanges));
    }

    /** Whether {@code target} means something to a reader: not a store's buffer, what only orders steps for the search, or anything at all. */
    private static boolean said(Object target) {
        return target != ANYTHING && !(target instanceof Unsaid) && !(target instanceof Ordering);
    }

    /** How many more targets than the first are printed. */
    private static final int SAID = 4;

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder(what);
        if (target != null && said(target)) {
            sb.append(' ').append(target);
        }
        int more = 0;
        for (Touch t : also) {
            if (t.target != TIME && said(t.target)) { // A deadline goes without saying.
                if (more++ == SAID) {
                    sb.append(", ...");
                    break;
                }
                sb.append(", ").append(t.target);
            }
        }
        return sb.append(site == null ? "" : " at " + site).toString();
    }
}
