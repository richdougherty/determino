package nz.rd.determino.interp.sched;

import java.util.List;

/** Everything there is: the last choice that has another option takes it in the next run, those before it stay, and what follows takes the first of each. */
public final class DepthFirst implements Order {
    private int[] script = {};

    @Override
    public String name() {
        return "depth first";
    }

    @Override
    public Chooser next() {
        return script == null ? null : new Along(script);
    }

    @Override
    public void ended(List<Trace.Choice> chose) {
        int last = chose.size() - 1;
        while (last >= 0 && chose.get(last).picked() + 1 == chose.get(last).of()) {
            last--;
        }
        script = last < 0 ? null : chose.subList(0, last + 1).stream().mapToInt(Trace.Choice::picked).toArray();
        if (script != null) {
            script[last]++;
        }
    }

    @Override
    public void startOver() {
        script = new int[0];
    }

    @Override
    public boolean canHaveAll() {
        return true;
    }

    @Override
    public boolean depthFirst() {
        return true;
    }

    /** Follows a list of choices, then takes the first of each. */
    private static final class Along implements Chooser {
        private final int[] script;
        private int made;

        Along(int[] script) {
            this.script = script;
        }

        @Override
        public int choose(String kind, int n) {
            int pick = made < script.length ? script[made] : 0;
            made++;
            if (pick >= n) {
                throw new IllegalStateException("choice " + (made - 1) + " is " + pick + " of " + n + " (" + kind + "): the same choices led somewhere else than before");
            }
            return pick;
        }

        @Override
        public boolean fresh() {
            return made >= script.length;
        }
    }
}
