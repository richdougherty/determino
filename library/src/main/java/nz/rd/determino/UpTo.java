package nz.rd.determino;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import nz.rd.determino.interp.sched.Offer;
import nz.rd.determino.interp.sched.Recording;
import nz.rd.determino.interp.sched.Steered;
import nz.rd.determino.interp.vm.Look;
import nz.rd.determino.interp.vm.Machine;

/**
 * Brings every run of a search to the same moment of a run that was made before. That run may have stopped its threads at other places than
 * the search does. So on the way there threads stop at every access, and one step there can be several here: it is over when the machine has
 * done as many bytecodes as it had then.
 */
final class UpTo {
    private record Step(long who, long bytecodes) {}

    /** Who took each step, and how many bytecodes the whole machine had done after it. */
    private final List<Step> steps = new ArrayList<>();
    /** What else was chosen, in order: each is asked for inside a step. */
    private final List<Recording.Taken> chosen = new ArrayList<>();
    /** What is changed from outside on the way, or there. */
    private final List<Put> puts;
    /** The same by the steps of the search's runs, which all take the same steps up to there: null until one has done them. */
    private List<Put> placed;
    final String words;

    /** {@code before[i]}: how many bytecodes the machine had done before step i of the run. */
    UpTo(Recording recording, int step, long[] before, List<Put> puts) {
        this.puts = puts;
        words = "step " + step + (puts.stream().noneMatch(p -> p.step() == step) ? "" : ", where "
                + puts.stream().filter(p -> p.step() == step).map(Put::toString).collect(java.util.stream.Collectors.joining(" and ")));
        for (Recording.Taken t : recording.taken()) {
            if (!t.kind().equals("step")) {
                chosen.add(t);
            } else if (steps.size() == step) {
                break;
            } else {
                steps.add(new Step(t.who(), before[steps.size() + 1]));
            }
        }
    }

    /** What was changed, and before which step of the runs that the search made. */
    List<Put> placed() {
        return placed == null ? List.of() : placed;
    }

    /** For one run; {@code then} has its word afterwards, or is null. */
    final class Once implements Steered.Driver, Machine.Watch {
        private final Script then;
        private int at;
        private int asked;
        private boolean begun;
        private Machine vm;
        /** The steps this run has taken, and what was changed in it so far. */
        private int taken;
        private final List<Put> done = new ArrayList<>();

        Once(Script then) {
            this.then = then;
        }

        @Override
        public void before(Machine vm, Supplier<List<Look.Option>> could) {
            this.vm = vm;
            put();
            taken++;
            if (then != null) {
                then.before(vm, could);
            }
        }

        /** Here already, and not only before the next step: a search that knows states again looks at them in between, and must see what was put. */
        @Override
        public void after(Machine vm) {
            put();
            if (then != null) {
                then.after(vm);
            }
        }

        private void put() {
            if (done.size() == puts.size()) {
                return;
            }
            there();
            while (done.size() < puts.size() && puts.get(done.size()).step() == at) {
                Put p = puts.get(done.size()).at(taken);
                p.into(vm);
                done.add(p);
            }
            if (done.size() == puts.size()) {
                if (placed != null && !placed.equals(done)) {
                    throw another("the changes were made at " + placed + " in one run of it, and at " + done + " in another");
                }
                placed = List.copyOf(done);
            }
        }

        private boolean there() {
            if (at < steps.size() && begun && vm.steps >= steps.get(at).bytecodes) {
                at++;
                begun = false;
            }
            return at == steps.size();
        }

        @Override
        public boolean over() {
            return there() && (then == null || then.over());
        }

        boolean stopsEverywhere(int thread) {
            if (thread == Machine.EVERY) {
                return !there();
            }
            return at < steps.size() || (then != null && then.stopsEverywhere(thread));
        }

        @Override
        public int pick(List<Offer> offers) {
            if (there()) {
                return then == null ? -1 : then.pick(offers);
            }
            for (int i = 0; i < offers.size(); i++) {
                if (offers.get(i).doer() == steps.get(at).who) {
                    begun = true;
                    return i;
                }
            }
            throw another("nobody can take its step " + at + " but " + offers);
        }

        @Override
        public int choose(String kind, int n) {
            if (asked == chosen.size()) {
                return -1;
            }
            Recording.Taken t = chosen.get(asked++);
            if (!t.kind().equals(kind) || t.picked() >= n) {
                throw another("it was " + t + " there, and now it is " + kind + " of " + n);
            }
            return t.picked();
        }

        private IllegalStateException another(String how) {
            return new IllegalStateException("a search can't be brought to " + words + ": " + how);
        }
    }
}
