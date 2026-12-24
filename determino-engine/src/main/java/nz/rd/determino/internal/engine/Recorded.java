package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.run.Choice;

/**
 * What one run of a search did, for {@link Expander} to say which runs it exposes: the choices it was given, then those it
 * made, and what its later siblings can be told by. {@link SearchRun} fills it as the run goes on.
 */
final class Recorded {
    sealed interface Node {}

    /**
     * A choice of who steps.
     *
     * @param sleep the agents asleep there
     * @param chosen which of {@code enabled} stepped
     * @param departuresBefore how many departures the run had made before it
     * @param repeat which repeat in a row the usual step is ({@link Repeats}): 1 if it isn't one
     * @param waiting the agents passed over before this choice whose steps nothing has raced with yet: a run that has
     *     one step here is pruned as it does. Empty if the search makes such runs all the same
     * @param among what the runs that depart here have in common, if they are leaves to foretell; else null
     * @param did what the step taken did: known in full once the next is
     */
    record Next(
            List<Choice.View> enabled,
            Map<String, Op> sleep,
            int chosen,
            int departuresBefore,
            long repeat,
            Set<String> waiting,
            Siblings.Node among,
            Did did)
            implements Node {}

    /**
     * What a step did: what it declared, and what its thread touched after it with no step ({@link Engine.Spi#unseen}). A
     * run that passes the step over is pruned if nothing races with either. Only this may be weighed in another run than the
     * one that took the step: what a step declares is not all it does.
     */
    static final class Did {
        private static final Op UNKNOWN = Op.use("unknown", Op.ANYTHING);

        /** The most that is listed of what one step touched: with more, it counts as touching anything. */
        private static final int MOST = 64;

        private Op op;
        private boolean known;

        Did(Op declared) {
            this.op = declared;
        }

        /** A step that did {@code op}, as is known already. */
        static Did known(Op op) {
            Did did = new Did(op);
            did.known = true;
            return did;
        }

        /** The run took it. */
        void taken() {
            known = true;
        }

        /** The run was pruned as it was to take it, as a step passed over before, which did {@code before} when it was taken. */
        void as(Op before) {
            op = op.and(before);
            known = true;
        }

        void unseen(Op touches) {
            op = and(op, touches);
        }

        /** What a step did that did {@code op} and then touched {@code touches}, as far as it is listed. */
        static Op and(Op op, Op touches) {
            return op.and(op.touchCount() < MOST ? touches : UNKNOWN); // Each is added to a copy.
        }

        /** What it declared, and touched so far as is known: for what need not be exact. */
        Op declared() {
            return op;
        }

        /** What it declared and touched; anything, if the run ended before it. */
        Op op() {
            return known ? op : op.and(UNKNOWN);
        }
    }

    /**
     * A choice among {@code size} options, of which the run took the first. {@code did} is what the step does that the
     * choice is part of; null if it was the only one there was to take.
     */
    record Resolve(int size, Map<String, Op> sleep, int departuresBefore, Did did) implements Node {}

    /**
     * A step taken where there was a choice, for the runs in which it takes another way: which write a read sees is a
     * choice too ({@link Resolve}), and what the thread does untold after the step may depend on it. The runs made in the
     * step's place, or after it at that choice, went by what it did in the run that took it ({@code did}). A run in which
     * it does more, another way, has them made again, to go by that as well ({@link Expander}).
     *
     * @param path a run's choices, of which the first {@code cut} led to {@code at}
     * @param went which of {@code at}'s agents took the step
     * @param before what had been taken there before, and what was asleep, in a search that keeps sleep sets
     * @param passed {@link Recorded#passed} of the run that made the choice
     */
    record Way(List<Object> path, int cut, Next at, int went, Map<String, Did> before, List<Op> passed, Did did) {}

    /** The choices the run was given: an agent's id or an option each. */
    final List<Object> prefix;
    /** What each step did that the prefix's departures passed over, in order, in the run that took it ({@link Did}). */
    final List<Op> passed;
    /** The choices it made past them, each one the search may branch from. */
    final List<Node> nodes = new ArrayList<>();
    /** What the step at the prefix's end did after its choice, if the prefix ends with one ({@link Way}); else null. */
    Did another;
    /** What it did past its prefix, if the runs that depart from it are leaves to foretell; else null. */
    Siblings.Steps past;
    /** The threads that keep the run alive, for {@link #past}'s sake. */
    final Set<String> keepers = new HashSet<>();
    /** Whether the run said that its steps don't tell all that its threads share ({@link Engine.Spi#sharesUnseen}). */
    boolean sharesUnseen;

    Recorded(List<Object> prefix, List<Op> passed) {
        this.prefix = prefix;
        this.passed = passed;
    }
}
