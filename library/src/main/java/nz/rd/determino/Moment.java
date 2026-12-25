package nz.rd.determino;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.interp.vm.Look;

/** A place in a run, between two steps. A small value: the world there is made anew, by running up to it, when it is asked for. */
public final class Moment {
    private final Run run;
    private final int step;
    /** What is to be changed here. */
    private final List<Put> puts;

    Moment(Run run, int step) {
        this(run, step, List.of());
    }

    private Moment(Run run, int step, List<Put> puts) {
        this.puts = puts;
        this.run = run;
        this.step = step;
    }

    public Run run() {
        return run;
    }

    public int step() {
        return step;
    }

    /** The world here, as a value. */
    public World world() {
        World[] w = new World[1];
        run.look(step, Put.before(here(), (vm, could) -> w[0] = new World(vm)));
        return reached(w[0]);
    }

    /** After the last step of a run that was stopped comes no moment: it was on its way. */
    private <T> T reached(T seen) {
        if (seen == null) {
            throw new IllegalStateException("the run does not come to step " + step + ": it was stopped before");
        }
        return seen;
    }

    /** The world here as text that no longer changes, to be kept and to be compared with that of another moment: {@code b.snapshot().since(a.snapshot())}. */
    public Snapshot snapshot() {
        Snapshot[] s = new Snapshot[1];
        run.look(step, Put.before(here(), (vm, could) -> s[0] = run.snapshot(step, vm)));
        return reached(s[0]);
    }

    /** The steps that could come next. */
    public List<String> choices() {
        List<String> all = new ArrayList<>();
        run.look(step, Put.before(here(), (vm, could) -> could.get().stream().map(Look.Option::toString).forEach(all::add)));
        return all;
    }

    /**
     * This moment with something else in memory, {@code path} as in {@link World#field}: a number, a character or a boolean of the
     * field's own type, a String, or null. {@link #fork} then says how it goes on; the run itself stays as it is, and so does what
     * a thread has read already. Where a processor had gone on with a guess of the old value, the run that follows can be none that
     * it makes: it then ends as {@link nz.rd.determino.interp.Ending#NO_RUN}.
     */
    public Moment put(Class<?> of, String path, Object value) {
        return put(of.getName(), path, value);
    }

    Moment put(String of, String path, Object value) {
        List<Put> all = new ArrayList<>(puts);
        all.add(new Put(step, of, path, value));
        Moment changed = new Moment(run, step, List.copyOf(all));
        changed.world(); // says at once if it can't be
        return changed;
    }

    /** As the look sees them, which begins here. */
    private List<Put> here() {
        return puts.stream().map(p -> new Put(0, p.className(), p.path(), p.value())).toList();
    }

    /** The run that goes another way from here: option {@code option} of {@link #choices}, and then each goes on as long as it can. */
    public Run fork(int option) {
        return run.fork(step, puts, option);
    }

    /** The run that a script gives from here: see {@link Setup#run}. */
    public Run fork(String... script) {
        return run.fork(step, puts, script);
    }

    /**
     * Searches from here: every run begins as this one did up to this moment, and what comes after is tried, up to {@code maxRuns}. A
     * script may first lead further, as in {@link Setup#script}. What it finds says nothing of runs that come here in another state, or
     * never come here. From a moment that was changed by {@link #put} it goes on from there with the change made.
     */
    public Search search(int maxRuns, String... script) {
        return run.search(step, puts, maxRuns, script);
    }

    public Moment next() {
        return run.at(step + 1);
    }

    public Moment before() {
        return run.at(step - 1);
    }

    @Override
    public String toString() {
        return run + " @" + step;
    }
}
