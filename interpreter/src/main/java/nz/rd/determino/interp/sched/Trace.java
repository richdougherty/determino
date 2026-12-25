package nz.rd.determino.interp.sched;

import java.util.ArrayList;
import java.util.List;

/** A chooser that follows a script as far as it goes, then another chooser, and writes down every choice made. */
public final class Trace implements Chooser {
    public record Choice(String kind, int of, int picked) {}

    private final int[] script;
    private final Chooser then;
    private final List<Choice> made = new ArrayList<>();

    private boolean open;
    private boolean marked;

    public Trace(int[] script, Chooser then) {
        this(script, then, true);
    }

    /** {@code open}: whether choices are open from the start, or only once the program says so. */
    public Trace(int[] script, Chooser then, boolean open) {
        this.script = script;
        this.then = then;
        this.open = open;
    }

    @Override
    public void open(boolean open) {
        this.open = open;
        marked = true;
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    /** Whether the program marked a stretch to search. */
    public boolean marked() {
        return marked;
    }

    @Override
    public int choose(String kind, int n) {
        return choose(kind, n, () -> then.choose(kind, n));
    }

    private int choose(String kind, int n, java.util.function.IntSupplier beyond) {
        int i = made.size();
        if (!open) {
            // Written down as a choice of one, so that a script still lines up and a search finds nothing to vary here.
            made.add(new Choice(kind, 1, 0));
            return other(kind, 1, 0);
        }
        int pick = i < script.length ? script[i] : beyond.getAsInt();
        if (pick >= n) {
            throw new IllegalStateException("the script's choice " + i + " is " + pick + " of " + n + " (" + kind + "): not this program's run");
        }
        made.add(new Choice(kind, n, pick));
        return other(kind, n, pick);
    }

    @Override
    public void told(String kind, int n, int pick) {
        made.add(new Choice(kind, 1, 0));
        taken.add(new Recording.Taken(kind, 0, open ? n : 1, pick));
    }

    private final List<Recording.Taken> taken = new ArrayList<>();
    private boolean picksStep;

    /** What is offered at the step being picked, for the chooser that goes on after the script. */
    private List<Offer> offered;

    @Override
    public int pick(List<Offer> offers) {
        offered = offers;
        try {
            return Chooser.super.pick(offers);
        } finally {
            offered = null;
        }
    }

    @Override
    public int next(List<Long> actors) {
        picksStep = true;
        int pick = actors.size() == 1 ? 0 : choose("step", actors.size(), () -> offered != null ? then.pick(offered) : then.next(actors));
        picksStep = false;
        taken.add(Recording.Taken.step(actors.get(pick)));
        return pick;
    }

    /** All that was decided, each step by its doer: see {@link Recording}. */
    public List<Recording.Taken> taken() {
        return List.copyOf(taken);
    }

    private int other(String kind, int of, int picked) {
        if (!picksStep) {
            taken.add(new Recording.Taken(kind, 0, of, picked));
        }
        return picked;
    }

    @Override
    public boolean fresh() {
        return open && made.size() >= script.length && then.fresh();
    }

    public List<Choice> made() {
        return made;
    }

    /** The choices as a script that replays this run. */
    public int[] script() {
        return made.stream().mapToInt(Choice::picked).toArray();
    }
}
