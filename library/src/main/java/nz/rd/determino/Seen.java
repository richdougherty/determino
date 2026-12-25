package nz.rd.determino;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import nz.rd.determino.interp.sched.Recording;
import nz.rd.determino.interp.vm.Look;
import nz.rd.determino.interp.vm.Machine;

/**
 * Four digits for each step of a run: a digest of who did what, with the value, and of the program's static fields before it. A run
 * made again is held against them, and stops at the first step that is another one, not only where a choice no longer fits.
 * Now and then a digest of the whole world as well, the interpreter's own: it sees what no step has touched yet. It has no words
 * for what differs, and is only good for the very interpreter that made it: another one may tell its state otherwise.
 */
final class Seen implements Machine.Watch {
    /** Of the way the digits are made, the words of a {@link Look.Option} included: raise it with any change to them. */
    static final int VERSION = 2;

    private static final int WORLDS = 16;

    private final long[] who;
    /** What the digits were, or null: nothing to compare with. */
    private final List<String> were;
    final List<String> digits = new ArrayList<>();
    /** The world's digits were these, or null, and those of this run. */
    private final List<String> worldsWere;
    final List<String> worlds = new ArrayList<>();
    /** A world every so many steps. */
    private final int every;
    private int now;
    /** The first world that is another one, in words, or null. A step that differs because of it says more, so the run goes on to that. */
    private String another;
    private Look.Option taken;
    private String fields;

    Seen(Recording recording, List<String> were, List<String> worldsWere) {
        this.who = recording.taken().stream().filter(t -> t.kind().equals("step")).mapToLong(Recording.Taken::who).toArray();
        this.were = were;
        this.worldsWere = worldsWere;
        this.every = 1 + who.length / WORLDS;
    }

    @Override
    public void before(Machine vm, Supplier<List<Look.Option>> could) {
        if (now++ % every == 0) {
            String is = Look.digits(vm);
            if (another == null && worldsWere != null && (worlds.size() >= worldsWere.size() || !worldsWere.get(worlds.size()).equals(is))) {
                another = "the world before step " + (now - 1) + " is not the one that was written down" + (now == 1 ? "" : "; it still was before step " + (now - 1 - every))
                        + ". The fields there: " + new World(vm).fields();
            }
            worlds.add(is);
        }
        taken = null;
        if (digits.size() < who.length) {
            // Not there: the replay itself is about to say so.
            taken = could.get().stream().filter(o -> o.actor() == who[digits.size()]).findFirst().orElse(null);
            fields = new World(vm).fields().toString();
        }
    }

    @Override
    public void after(Machine vm) {
        if (taken == null) {
            return;
        }
        int step = digits.size();
        String what = taken.who() + " " + taken.what() + taken.value().get();
        digits.add("%04x".formatted(RunFile.digits(what + "\n" + fields)));
        if (were != null && (step >= were.size() || !were.get(step).equals(digits.get(step)))) {
            throw new IllegalStateException("step " + step + " is not the one that was written down. It is now: " + what + (taken.where() == null ? "" : "   " + taken.where())
                    + "\nand the fields before it: " + fields + (another == null ? "" : "\nand " + another));
        }
    }

    /** At the end of the run: fails if a world was another one, though no step was. */
    void ended() {
        if (another != null) {
            throw new IllegalStateException(another + "\nNo step looks different, though: they look the same.");
        }
    }
}
