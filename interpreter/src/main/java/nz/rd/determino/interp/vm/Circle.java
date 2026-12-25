package nz.rd.determino.interp.vm;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import nz.rd.determino.interp.Digest;
import nz.rd.determino.interp.sched.Chooser;
import nz.rd.determino.interp.sched.Trace;

/**
 * Makes a run to a state from which nothing ends, and from there one turn of the circle: whoever has waited longest steps next, until
 * the machine is back in a state it was in and everybody who can step there has done so since. Those steps could come again and again.
 */
public final class Circle implements Chooser {
    private final int[] to;
    private final Trace trace;
    private final Map<Digest.Key, Integer> met = new HashMap<>();
    private final Map<Long, Integer> last = new HashMap<>();
    private int steps;
    private int from = -1;
    /** The machine that asks. */
    public Machine vm;

    /** {@code to}: the choices that lead to the state. */
    public Circle(int[] to, boolean open) {
        this.to = to;
        this.trace = new Trace(to, new Chooser() {
            @Override
            public int choose(String kind, int n) {
                return 0;
            }

            @Override
            public int next(List<Long> actors) {
                int longest = 0;
                for (int i = 1; i < actors.size(); i++) {
                    longest = stepped(actors.get(i)) < stepped(actors.get(longest)) ? i : longest;
                }
                return longest;
            }
        }, open);
    }

    private int stepped(long actor) {
        return last.getOrDefault(actor, -1);
    }

    /** The step before which the machine was in the state that it came back to after the last one; -1: it didn't. */
    public int from() {
        return from;
    }

    public Trace trace() {
        return trace;
    }

    @Override
    public int next(List<Long> actors) {
        if (trace.made().size() >= to.length) {
            Integer was = met.putIfAbsent(MachineState.of(vm), steps);
            if (was != null && actors.stream().allMatch(a -> stepped(a) >= was)) {
                from = was;
                throw new Machine.Spins();
            }
        }
        int pick = trace.next(actors);
        last.put(actors.get(pick), steps++);
        return pick;
    }

    @Override
    public int choose(String kind, int n) {
        return trace.choose(kind, n);
    }

    @Override
    public void told(String kind, int n, int pick) {
        trace.told(kind, n, pick);
    }

    @Override
    public void open(boolean open) {
        trace.open(open);
    }

    @Override
    public boolean isOpen() {
        return trace.isOpen();
    }
}
