package nz.rd.determino.internal.engine;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Spins;

/**
 * One run of a bounded search, as its oracle and listener: it replays a prefix of choices, then takes the first agent
 * not asleep at each choice, and {@linkplain #recorded records} the choices it made, so that the search can branch from
 * each ({@link Expander}).
 * Under {@link Reduction#NEEDED_DEPARTURES} it follows each departure until something races with the step
 * it passed over, and abandons the run ({@link Engine.Prune}) if that step is taken with nothing having raced with it;
 * under {@link Reduction#SLEEP_SETS} it keeps the sleep set.
 */
final class SearchRun implements Oracle, Engine.Listener {
    private final Expander rules;
    /** Its choices are the prefix: what is replayed. */
    private final Recorded recorded;

    private final Map<String, Op> sleepAfterPrefix;
    /** Whether the run may tell of later ones, being at the bound. */
    private final boolean leaf;
    /** Whether the runs that depart from this one are at the bound, and so leaves to foretell. */
    private final boolean foretelling;
    /** How much of the prefix has been replayed. */
    private int position;

    private int departures;
    private final Repeats repeats;
    private final PassedOver passedOver = new PassedOver();
    /** Null while the prefix replays; set just after its last choice has been acted on. */
    private Map<String, Op> sleep;

    private boolean installAfterStep;
    /** What the step does that was just chosen, and what the last step did, if the run exposes others there; else null. */
    private Recorded.Did chosen, did;
    /** What the prefix's last step does, for this run to say ({@link Explorer.Child#did}); else null. */
    private final Recorded.Did departs;
    /** Whether the prefix ends with a step that takes another way ({@link Explorer.Child#way}), and what it does then is asked. */
    private final boolean another;
    /** How many of {@link Recorded#passed} have been passed over again. */
    private int passed;
    /** The steps this run has taken. */
    private long steps;
    /** The blocked agents at the last choice noted for {@link Recorded#past}, kept while they stay the same. */
    private List<Choice.View> lastBlocked = List.of();
    /** Whether the run has been found to be needless, and is being finished ({@link Expander#finishes}). */
    private boolean needless;
    /** If this run is a leaf that may tell of later ones, what it shows them; else null. */
    private Siblings.Shown shown;

    /**
     * The run {@code at} of a search with these {@code rules}: {@link Explorer.Child#prefix}'s choices (an agent id or an
     * option), with {@link Explorer.Child#departures} departures among them, then {@link Explorer.Child#sleep} asleep. A
     * {@link Explorer.Child#leaf leaf} keeps what it {@link #shown() shows} its later siblings.
     */
    SearchRun(Expander rules, Explorer.Child at) {
        this.rules = rules;
        this.recorded = new Recorded(at.prefix(), at.passed());
        this.sleepAfterPrefix = new HashMap<>();
        at.sleep().forEach((id, step) -> sleepAfterPrefix.put(id, step.op()));
        this.departs = at.did();
        this.another = at.way() != null && at.did() == null;
        this.departures = at.departures();
        this.leaf = at.leaf() != null;
        this.foretelling = rules.foresees() && departures + 1 == rules.bound();
        this.repeats = new Repeats(rules.spins() != Spins.EVERY);
        if (recorded.prefix.isEmpty()) {
            sleep = new HashMap<>();
            pastPrefix();
        }
    }

    private void pastPrefix() {
        if (foretelling) {
            recorded.past = new Siblings.Steps();
        }
    }

    /** The run is like another, which the search makes: it ends here, or goes on in the usual order, exposing nothing more. */
    private void needless() {
        if (!rules.finishes()) {
            throw new Engine.Prune();
        }
        needless = true;
    }

    /** Whether the run was finished though it had been found to be needless. */
    boolean wasNeedless() {
        return needless;
    }

    /** What the run did, once it is over. */
    Recorded recorded() {
        return recorded;
    }

    /** What raced with the steps the run passed over, in order ({@link PassedOver#races}). */
    List<String> races() {
        return passedOver.races();
    }

    /** What this run, if a leaf, shows its later siblings; null if nothing. */
    Siblings.Shown shown() {
        return recorded.sharesUnseen ? null : shown;
    }

    @Override
    public void unseen(Op touches) {
        if (needless) {
            return;
        }
        // It races as a step does with what was passed over: the thread passed over would have come first.
        if (sleep != null) {
            sleep.values().removeIf(op -> op.conflicts(touches));
        }
        passedOver.raced(op -> op.conflicts(touches), op -> touches + " raced with");
        if (did != null) {
            did.unseen(touches);
        }
        if (recorded.past != null) {
            recorded.past.unseen(touches);
        }
        if (shown != null) {
            shown.unseen(touches);
        }
    }

    /** {@link Engine.Spi#asksUses}. */
    boolean asksUses() {
        return foretelling || leaf; // While the prefix replays too: an object's first use names it, in every run alike.
    }

    /** {@link Engine.Spi#uses}. */
    void uses(Op touches) {
        if (needless) {
            return;
        }
        if (recorded.past != null) {
            recorded.past.uses(touches);
        }
        if (shown != null) {
            shown.uses(touches);
        }
    }

    /** Thread {@code id}, just made, is no daemon: the run goes on until it has ended. */
    void keepsAlive(String id) {
        if (foretelling) {
            recorded.keepers.add(id);
        }
    }

    /** {@link Engine.Spi#sharesUnseen}. */
    void sharesUnseen() {
        recorded.sharesUnseen = true;
    }

    @Override
    public int next(Choice.Next c) {
        if (needless) {
            return 0;
        }
        boolean replaying = position < recorded.prefix.size();
        long repeat = replaying ? 0 : repeats.of(c.enabled().get(0));
        int chosen = replaying ? replay(c) : firstAwake(c);
        if (needless) {
            return 0;
        }
        boolean departing = replaying && leaf && position == recorded.prefix.size();
        if (!replaying) {
            this.chosen = new Recorded.Did(AgentView.of(c.enabled().get(chosen)).op());
        } else {
            this.chosen = position == recorded.prefix.size() ? departs : null;
        }
        if (!replaying && !rules.foresees()) {
            recorded.nodes.add(new Recorded.Next(c.enabled(), copy(sleep), chosen, departures, repeat, Set.of(), null, this.chosen));
        }
        if (rules.reduction() == Reduction.NEEDED_DEPARTURES) {
            // A thread waiting for what a step would change races with that step, though it takes none meanwhile.
            passedOver.raced(op -> waitedFor(c.blocked(), op), op -> waiter(c.blocked(), op));
            Op usual = chosen == 0 ? null : passedOver(c.enabled().get(0));
            if (departing) {
                shown = new Siblings.Shown(usual);
            }
            if (shown != null) {
                shown.blocked(c.blocked());
            }
            if (!replaying && rules.foresees()) { // Here, as what this choice races with is known now.
                Set<String> waiting = passedOver.agents();
                recorded.nodes.add(new Recorded.Next(
                        c.enabled(),
                        copy(sleep),
                        chosen,
                        departures,
                        repeat,
                        waiting,
                        recorded.past == null ? null : among(c, waiting),
                        this.chosen));
            }
            if (chosen != 0) {
                passesOver(c, chosen, usual);
            }
        }
        if (!replaying && chosen != 0) {
            departures++;
        }
        return chosen;
    }

    /** The agent the prefix has step here. */
    private int replay(Choice.Next c) {
        Object id = recorded.prefix.get(position++);
        int chosen = 0;
        while (chosen < c.size() && !c.enabled().get(chosen).id().equals(id)) {
            chosen++;
        }
        if (chosen == c.size()) { // The program didn't run as it did before (or a choice of another kind is here).
            throw new Engine.Diverged(
                    "at " + c.key() + " the search runs " + id + ", which can't run: " + c.enabled());
        }
        if (position == recorded.prefix.size()) {
            installAfterStep = true;
            pastPrefix();
        }
        return chosen;
    }

    /** The first agent that isn't asleep; the run is given up if there is none, or that is a departure too many. */
    private int firstAwake(Choice.Next c) {
        for (int i = 0; i < c.size(); i++) {
            if (!sleep.containsKey(c.enabled().get(i).id())) {
                if (i != 0 && departures + 1 > rules.bound()) {
                    break; // And so is any other.
                }
                return i;
            }
        }
        needless();
        return 0;
    }

    /** What {@code usual}'s step, passed over now, did in the run that took it. */
    private Op passedOver(Choice.View usual) {
        return passed < recorded.passed.size() ? recorded.passed.get(passed++) : AgentView.of(usual).op();
    }

    /** {@code chosen} steps before the usual agent: that one's step waits for something to race with it, if nothing does yet. */
    private void passesOver(Choice.Next c, int chosen, Op did) {
        Choice.View usual = c.enabled().get(0);
        PassedOver.Passed went = new PassedOver.Passed(c.enabled().get(chosen), usual);
        if (AgentView.of(c.enabled().get(chosen)).rank() == Engine.Rank.LAZY
                && !Expander.busyWithout(c.enabled(), chosen, passedOver.ops(), did)) {
            // The clock or the spinners' turn ahead of work: how long it takes depends on whether
            // anything else could step. If the steps it passes are all there is to do, then taken
            // after them it would find the machine idle: it races with them, whatever they touch.
            passedOver.raced(op -> true, op -> "time passing raced with");
            passedOver.raced(went, () -> "time passing raced with");
        } else if (waitedFor(c.blocked(), did)) {
            passedOver.raced(went, () -> waiter(c.blocked(), did));
        } else {
            passedOver.add(went, did);
        }
    }

    private Siblings.Node among(Choice.Next c, Set<String> waiting) {
        List<Choice.View> blocked = c.blocked();
        boolean same = blocked.size() == lastBlocked.size();
        for (int i = 0; same && i < blocked.size(); i++) {
            same = Siblings.same(AgentView.of(blocked.get(i)).op(), AgentView.of(lastBlocked.get(i)).op()) && blocked.get(i).id().equals(lastBlocked.get(i).id());
        }
        if (!same) {
            lastBlocked = blocked;
        }
        return new Siblings.Node(c.enabled(), lastBlocked, waiting, steps, recorded.past.size(), chosen);
    }

    @Override
    public int resolve(Choice.Resolve c) {
        if (position < recorded.prefix.size()) {
            Object v = recorded.prefix.get(position++);
            if (!(v instanceof Integer i) || i < 0 || i >= c.size()) {
                throw new Engine.Diverged("at " + c.key() + " the search takes option " + v + " of " + c.options()
                        + " (" + c.what() + ")");
            }
            if (position == recorded.prefix.size()) {
                sleep = new HashMap<>(sleepAfterPrefix);
                if (another) {
                    did = Recorded.Did.known(Op.local("another way"));
                    recorded.another = did;
                }
                pastPrefix();
            }
            return i;
        }
        if (needless) {
            return 0;
        }
        recorded.nodes.add(new Recorded.Resolve(c.size(), copy(sleep), departures, did));
        return 0;
    }

    @Override
    public void onStep(Choice.View agent) {
        onStep(agent, List::of);
    }

    @Override
    public void onStep(Choice.View agent, Supplier<List<Choice.View>> blocked) {
        if (needless) {
            return;
        }
        repeats.step(agent);
        if (!passedOver.isEmpty()) {
            String id = passedOver.waiting(agent.id()) != null
                    ? agent.id()
                    : agent.instead(); // The step that was passed over, taken by another hand.
            Op waited = id == null ? null : passedOver.waiting(id);
            // Asked here too: when it is the only agent left that can step, there was no choice to ask at.
            if (waited != null) {
                PassedOver.Passed went = passedOver.remove(id);
                List<Choice.View> waiting = blocked.get();
                if (shown != null) {
                    shown.blocked(waiting); // Here too: with nobody else to step, there was no choice to note it at.
                }
                if (!waitedFor(waiting, waited)) {
                    if (shown != null) {
                        shown.pruned(id, agent);
                    }
                    if (chosen != null) {
                        chosen.as(waited);
                    }
                    needless(); // Nothing raced with the step it was made to wait with.
                    return;
                }
                passedOver.raced(went, () -> waiter(waiting, waited));
            }
            passedOver.raced(op -> op.conflicts(AgentView.of(agent).op()), op -> agent + " raced with");
        }
        steps++;
        did = chosen;
        if (did != null) {
            did.taken();
        }
        chosen = null;
        if (recorded.past != null) {
            recorded.past.add(agent);
        }
        if (shown != null) {
            shown.step(agent);
        }
        if (installAfterStep) {
            installAfterStep = false;
            sleep = new HashMap<>(sleepAfterPrefix);
            sleep.values().removeIf(op -> op.conflicts(AgentView.of(agent).op()));
            return;
        }
        if (sleep == null) {
            return;
        }
        if (sleep.containsKey(agent.id()) || (agent.instead() != null && sleep.containsKey(agent.instead()))) {
            needless(); // Stepped without a choice (alone, or overdue) though asleep.
            return;
        }
        sleep.values().removeIf(op -> op.conflicts(AgentView.of(agent).op()));
    }

    private static boolean waitedFor(List<Choice.View> blocked, Op op) {
        for (Choice.View b : blocked) {
            if (op.conflicts(AgentView.of(b).op())) {
                return true;
            }
        }
        return false;
    }

    private static String waiter(List<Choice.View> blocked, Op op) {
        for (Choice.View b : blocked) {
            if (op.conflicts(AgentView.of(b).op())) {
                return b + " was waiting on";
            }
        }
        return "something was waiting on";
    }

    /** Most searches keep no sleep set. */
    private static Map<String, Op> copy(Map<String, Op> sleep) {
        return sleep.isEmpty() ? Map.of() : new HashMap<>(sleep);
    }
}
