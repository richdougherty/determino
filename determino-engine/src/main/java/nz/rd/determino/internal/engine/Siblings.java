package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Reduction;

/**
 * The runs that depart from one run (their parent) as their last departure, and which of them needn't be made, because
 * one made before shows that they would be pruned ({@link Reduction#NEEDED_DEPARTURES}). Such a run (a
 * <em>leaf</em>: at the bound, so it exposes no runs) would give no outcome, and leaving it out changes nothing but how
 * many runs are made.
 *
 * <p>Say the parent's usual agent at one of its choices is {@code u}, whose step is {@code U}, and the leaf has agent
 * {@code a} step instead. It is pruned if {@code u} then steps with nothing having raced with {@code U}. Say too that an
 * earlier leaf had the same {@code a} step at an earlier choice of the parent's, and call {@code T} the parent's steps
 * from that choice to this one, and {@code S} what the earlier leaf did from its departure until {@code u} first stepped
 * (or until it was pruned for a step that both leaves pass over). If no step of {@code T} conflicts with
 * a step of {@code S}, no agent has steps in both, and {@code T} let nobody go on who couldn't before, then after
 * {@code T} the program does {@code S} just as it did before {@code T}: each step finds what it found, and the usual
 * order, which remembers only who is running, chooses the same agents. If besides nothing in {@code S} conflicts with
 * {@code U}, and nobody who waits meanwhile waits for what {@code U} changes, the leaf does {@code S}, {@code u} steps,
 * and the leaf is pruned.
 *
 * <p>What a step's {@link Op} doesn't say has to be asked besides:
 * <ul>
 *   <li>A run ends once every thread that keeps it going has ended. So a thread's end in {@code T} and one in {@code S}
 *       count as a conflict, unless the agent whose step the leaf is pruned at is itself a thread that keeps it going: it
 *       has that step to take yet, so the run ends in neither.
 *   <li>A thread that finds it is spinning stands aside, which depends on whether anyone touched what its earlier turns
 *       did. So {@code S} is followed only up to a pause.
 *   <li>An object is named by the thread that first uses it. One that {@code T} or {@code u} was first to use and that
 *       {@code S} used too has another name there ({@link Named}). One used before the earlier leaf departed has not.
 *   <li>A thread may do what no step tells, as take a lock that is free in code that isn't stepped inside. The layer
 *       above says so ({@link Engine.Spi#unseen}), and it counts as part of the thread's last step; or it says that
 *       threads may share anything unseen ({@link Engine.Spi#sharesUnseen}), and then nothing is foretold here.
 *   <li>Two threads' uses of one object may end the run though neither is a step ({@link Engine.Spi#uses}). They count as
 *       part of the threads' last steps, here alone: the runs that a run exposes don't go by them.
 *   <li>The leaf must get as far as {@code u}'s step within the step limit.
 * </ul>
 *
 * <p>Each earlier leaf is compared with the steps of {@code T} once, however many later leaves it is asked about, so a
 * long run costs no more a step than a short one. Only the latest leaf made for each {@code a} is kept.
 *
 * <p>Not thread-safe.
 */
final class Siblings {
    /** A leaf's place among its siblings: {@code alt} steps at the parent's {@code node}, in place of the usual agent. */
    record Leaf(Siblings among, Node node, String alt) {}

    /**
     * A choice of the parent's: the agents that could step, usual first; those that couldn't; the agents passed over
     * before it that still wait for something to race with their steps; and how many steps the parent had taken, in all
     * and since its prefix; and what the usual agent's step did.
     */
    record Node(List<Choice.View> enabled, List<Choice.View> blocked, Set<String> waiting, long steps, int at, Recorded.Did did) {}

    /** What {@link Op}s don't say: a thread's end may end the run. */
    private static final Op LIVES = Op.change("end", Op.sentinel("the run's end"));

    private static final int NEVER = Integer.MAX_VALUE;

    /** The parent's steps since its prefix. */
    private final Steps parent;
    private final long stepLimit;
    /** The parent's threads that keep it going: those that aren't daemons. */
    private final Set<String> keepers;
    /** The latest leaf made for each agent, if anything can be told from it. */
    private final Map<String, Earlier> latest = new HashMap<>();

    /**
     * The leaves of a run that, past its prefix, took the steps {@code parent}, each of at most {@code stepLimit} steps;
     * the run goes on until each thread of {@code keepers} has ended.
     */
    Siblings(Steps parent, long stepLimit, Set<String> keepers) {
        this.keepers = keepers;
        this.parent = parent;
        this.stepLimit = stepLimit;
    }

    /** Whether two ops are the same: mostly the same object, except one that is put together each time it is asked for. */
    static boolean same(Op a, Op b) {
        return a == b || a.equals(b);
    }

    /** The same siblings, none made yet: for a second opinion ({@link ParallelSearch}). */
    Siblings again() {
        return new Siblings(parent, stepLimit, keepers);
    }

    /** Whether {@code leaf} would be pruned, as far as the leaves made so far show. */
    boolean foretell(Leaf leaf) {
        Earlier e = latest.get(leaf.alt());
        return e != null && e.foretells(leaf.node());
    }

    /** Why {@link #foretell} says what it does, for a report. */
    String describe(Leaf leaf) {
        Earlier e = latest.get(leaf.alt());
        return "foretold by the run of " + leaf.alt() + " at " + e.node.enabled() + ", which took " + e.did.steps
                + " while " + e.did.waited + " waited" + (e.did.prunedAt == null ? "" : " and was pruned at " + e.did.prunedAt)
                + "; between them " + parent.between(e.node.at(), leaf.node().at()) + "; now " + leaf.node().enabled()
                + " while " + leaf.node().blocked() + " waited";
    }

    /** Notes what {@code leaf}'s run did, null if it kept no record. */
    void made(Leaf leaf, Shown did) {
        Earlier e = latest.get(leaf.alt());
        if (did != null && (e == null || e.node.at() <= leaf.node().at())) { // Later, unless made at once with it.
            latest.put(leaf.alt(), new Earlier(leaf.node(), did));
        }
    }

    /** Some steps of a run, in order: each one's op, who took it, and in whose place (mostly null). */
    static final class Steps {
        private final List<Op> ops = new ArrayList<>();
        private final List<String> who = new ArrayList<>();
        private final List<String> instead = new ArrayList<>();

        void add(Choice.View agent) {
            if (!used.isEmpty()) {
                used.clear();
            }
            ops.add(AgentView.of(agent).op());
            who.add(agent.id());
            instead.add(agent.instead());
        }

        /**
         * The last step's thread has touched this too, with no step ({@link Engine.Spi#unseen}). No more is listed than
         * {@link Recorded.Did} does: a run made goes by that, so what is foretold must.
         */
        void unseen(Op touches) {
            if (!ops.isEmpty()) { // Else it was before the runs that this tells of part.
                ops.set(ops.size() - 1, Recorded.Did.and(ops.get(ops.size() - 1), touches));
            }
        }

        /** The most uses kept of one step's: with more, the step counts as one that may use anything. */
        private static final int USES = 32;

        private static final Op MANY = Op.use("many uses", Op.ANYTHING);

        /** What {@link #uses} has told of the last step. */
        private final Set<Op> used = new HashSet<>();

        /** The last step's thread has used this too ({@link Engine.Spi#uses}). */
        void uses(Op touches) {
            if (used.size() < USES && used.add(touches)) {
                unseen(used.size() == USES ? MANY : touches);
            }
        }

        int size() {
            return ops.size();
        }

        /** Before which of these steps each object has its name, for the first {@link #looked} steps. */
        private final Map<String, Integer> names = new HashMap<>();

        private int looked;

        /** Whether a step before the {@code before}th touches {@code object}: then it had its name by then. */
        boolean named(String object, int before) {
            for (; looked < before; looked++) {
                Op op = ops.get(looked);
                for (int i = 0, n = op.touchCount(); i < n; i++) {
                    Named name = Named.of(op.touchTarget(i));
                    if (name != null) {
                        names.putIfAbsent(name.object, looked);
                    }
                }
            }
            Integer first = names.get(object);
            return first != null && first < before;
        }

        List<String> between(int from, int to) {
            List<String> l = new ArrayList<>();
            for (int i = from; i < to; i++) {
                l.add(who.get(i) + " (" + ops.get(i) + ")");
            }
            return l;
        }

        @Override
        public String toString() {
            return between(0, size()).toString();
        }
    }

    /**
     * What a leaf did from its departure on, for as long as it can tell of a later one: until something races with the
     * first step it passed over, which is in every {@code T}.
     */
    static final class Shown {
        private final Op passed;
        private final Steps steps = new Steps();
        /** The steps that agents who couldn't step waited to take, and how many steps had been taken when each was seen. */
        private final List<Op> waited = new ArrayList<>();
        private final List<Integer> waitedAt = new ArrayList<>();
        private List<Choice.View> lastBlocked = List.of();
        /** A later leaf's {@code u} must step before more than this many steps. */
        private int until = NEVER;
        /** Whether there is no more to note. */
        private boolean over;
        /** Whose step it was pruned at, or null. */
        private String prunedAt;

        Shown(Op passed) {
            this.passed = passed;
        }

        void blocked(List<Choice.View> blocked) {
            if (over) {
                return;
            }
            for (int i = 0, n = blocked.size(); i < n; i++) {
                Op op = AgentView.of(blocked.get(i)).op();
                if (i < lastBlocked.size() && same(AgentView.of(lastBlocked.get(i)).op(), op)) {
                    continue; // As it was a step ago, mostly.
                }
                if (op.conflicts(passed)) {
                    stop(steps.size() - 1);
                    return;
                }
                waited.add(op);
                waitedAt.add(steps.size());
            }
            lastBlocked = blocked;
        }

        void step(Choice.View agent) {
            if (over) {
                return;
            }
            int at = steps.size();
            steps.add(agent);
            if (AgentView.of(agent).op().conflicts(passed) || conflict(AgentView.of(agent).op(), SpinTurn.SPINNING)) {
                stop(at);
            }
        }

        void unseen(Op touches) {
            if (over) {
                return;
            }
            steps.unseen(touches);
            if (touches.conflicts(passed)) {
                stop(steps.size() - 1);
            }
        }

        void uses(Op touches) {
            if (!over) {
                steps.uses(touches);
            }
        }

        /** It is pruned as {@code stepper} takes {@code passed}'s step: itself, or another in its place. */
        void pruned(String passed, Choice.View stepper) {
            if (!over) {
                if (!stepper.id().equals(passed)) {
                    steps.add(stepper);
                }
                prunedAt = passed;
                over = true;
            }
        }

        private void stop(int until) {
            this.until = until;
            over = true;
        }

        private static boolean conflict(Op op, Object target) {
            for (int i = 0, n = op.touchCount(); i < n; i++) {
                if (op.touchTarget(i) == target) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * A target in an object that a thread gave its name, {@code Class@thread#n}, when it was the first to use it. Two runs
     * that part before anyone has used the object may know it under two names.
     *
     * @param object the object's name
     * @param by the thread
     * @param rest the target without {@code @thread#n}
     */
    record Named(String object, String by, String rest) {
        /** Null if {@code target} holds no such name. */
        static Named of(Object target) {
            if (!(target instanceof String s)) {
                return null;
            }
            int at = s.indexOf('@');
            int number = at < 0 ? -1 : s.indexOf('#', at);
            if (number < 0) {
                return null;
            }
            int end = number + 1;
            while (end < s.length() && s.charAt(end) >= '0' && s.charAt(end) <= '9') {
                end++;
            }
            return new Named(s.substring(0, end), s.substring(at + 1, number), s.substring(0, at) + s.substring(end));
        }
    }

    /** A leaf made before, and how much of what it did still holds after the parent's steps since. */
    private final class Earlier {
        private final Node node;
        private final Shown did;
        /** How much of it holds: a later leaf's {@code u} must step before more than this many steps. */
        private int until;
        /** As {@link #until}, unless a thread that keeps the run going is still to step: threads have ended since. */
        private int untilEnds = NEVER;
        /** Where each target is first touched, and first changed; made when first needed, as is all below. */
        private Map<Object, int[]> touched;

        /**
         * The same for targets named by who first used them: by what is left without that, then by who it was, for all of
         * that thread's at once (so a long list's nodes aren't each compared with each).
         */
        private Map<String, Map<String, int[]>> named;

        private int firstTouch = NEVER, firstAnything = NEVER;
        /** Where each agent first steps. */
        private Map<String, Integer> firstStep;

        private Set<String> couldStep;
        /** How many of the parent's steps have been compared, and who took those since the leaf. */
        private int compared;

        private final Set<String> stepped = new HashSet<>();

        Earlier(Node node, Shown did) {
            this.node = node;
            this.did = did;
            this.until = did.until;
            this.compared = node.at();
        }

        boolean foretells(Node later) {
            if (until < 0 || later.at() <= node.at()) {
                return false;
            }
            if (touched == null) {
                index();
            }
            compare(later.at());
            Choice.View usual = later.enabled().get(0);
            // With what the usual agent did after its step, unseen, and used. If the parent was pruned there, what it did before.
            Op passed = later.at() < parent.size() ? parent.ops.get(later.at()) : later.did().op();
            Integer at = firstStep.get(usual.id());
            // How many steps come before the usual agent's, and how many have to hold: that one too, if another took it
            // in its place, since that is what the other was about to do.
            int end, holds;
            String prunedAt;
            if (at != null) {
                end = at;
                holds = did.steps.who.get(at).equals(usual.id()) ? at : at + 1;
                prunedAt = usual.id();
            } else if (did.prunedAt != null
                    && (did.prunedAt.equals(usual.id()) || later.waiting().contains(did.prunedAt))) {
                end = did.steps.size();
                holds = end;
                prunedAt = did.prunedAt;
            } else {
                return false;
            }
            if (holds > untilEnds && !keepers.contains(prunedAt)) {
                return false;
            }
            if (holds > until || later.steps() + end + 1 > stepLimit || firstConflict(passed) < end) {
                return false;
            }
            for (int i = 1; i < later.enabled().size(); i++) {
                Choice.View v = later.enabled().get(i);
                if (!couldStep.contains(v.id()) || (stepped.contains(v.id()) && firstConflict(AgentView.of(v).op()) < end)) {
                    return false; // It might step before others now, or be kept from stepping and wait.
                }
            }
            for (int i = 0; i < later.blocked().size(); i++) {
                Choice.View v = later.blocked().get(i);
                if (AgentView.of(v).op().conflicts(passed) || (stepped.contains(v.id()) && firstConflict(AgentView.of(v).op()) < end)) {
                    return false; // It waits for the usual agent's step, or might be let go on.
                }
            }
            return true;
        }

        /** Compares the parent's steps up to {@code to} that haven't been. */
        private void compare(int to) {
            for (; compared < to && until >= 0; compared++) {
                Op op = parent.ops.get(compared);
                until = Math.min(until, firstConflict(op));
                if (op.what().equals(Engine.END)) {
                    untilEnds = Math.min(untilEnds, firstConflict(LIVES));
                }
                stepped(parent.who.get(compared));
                stepped(parent.instead.get(compared));
            }
        }

        private void stepped(String agent) {
            if (agent != null && stepped.add(agent)) {
                until = Math.min(until, firstStep.getOrDefault(agent, NEVER));
            }
        }

        /**
         * After how many steps a later leaf's {@code u} may step at most, if {@code op} is taken before or waits
         * meanwhile: no step before that conflicts with it, nor does anything waited for by then.
         */
        private int firstConflict(Op op) {
            if (op.isLocal()) {
                return NEVER;
            }
            int first = firstAnything;
            for (int i = 0, n = op.touchCount(); i < n; i++) {
                Object target = op.touchTarget(i);
                if (target == Op.ANYTHING) {
                    return firstTouch;
                }
                int[] at = touched.get(target);
                if (at != null) {
                    first = Math.min(first, op.touchChanges(i) ? at[0] : at[1]);
                }
                Named name = Named.of(target);
                // An object named before the leaf departed has that name in both, and so no other.
                if (name != null && !parent.named(name.object, node.at())) {
                    for (Map.Entry<String, int[]> other : named.getOrDefault(name.rest, Map.of()).entrySet()) {
                        // One thread's names for what it was first to use before the leaf departed are the same in both.
                        if (!other.getKey().equals(name.by) || firstStep.containsKey(name.by)) {
                            first = Math.min(first, op.touchChanges(i) ? other.getValue()[0] : other.getValue()[1]);
                        }
                    }
                }
            }
            return first;
        }

        private void index() {
            touched = new HashMap<>();
            named = new HashMap<>();
            firstStep = new HashMap<>();
            couldStep = new HashSet<>();
            for (Choice.View v : node.enabled()) {
                couldStep.add(v.id());
            }
            Steps s = did.steps;
            for (int i = 0; i < s.size(); i++) {
                Op op = s.ops.get(i);
                touches(op, i);
                if (op.what().equals(Engine.END)) {
                    touches(LIVES, i);
                }
                firstStep.putIfAbsent(s.who.get(i), i);
                if (s.instead.get(i) != null) {
                    firstStep.putIfAbsent(s.instead.get(i), i);
                }
            }
            for (int i = 0; i < did.waited.size(); i++) {
                touches(did.waited.get(i), did.waitedAt.get(i) - 1); // It waited as that step was chosen, if not before.
            }
        }

        private void touches(Op op, int at) {
            for (int i = 0, n = op.touchCount(); i < n; i++) {
                Object target = op.touchTarget(i);
                firstTouch = Math.min(firstTouch, at);
                if (target == Op.ANYTHING) {
                    firstAnything = Math.min(firstAnything, at);
                }
                note(touched.computeIfAbsent(target, t -> new int[] {NEVER, NEVER}), at, op.touchChanges(i));
                Named name = Named.of(target);
                if (name != null) {
                    note(
                            named.computeIfAbsent(name.rest, k -> new HashMap<>(4))
                                    .computeIfAbsent(name.by, k -> new int[] {NEVER, NEVER}),
                            at,
                            op.touchChanges(i));
                }
            }
        }

        private static void note(int[] first, int at, boolean changes) {
            first[0] = Math.min(first[0], at);
            if (changes) {
                first[1] = Math.min(first[1], at);
            }
        }
    }
}
