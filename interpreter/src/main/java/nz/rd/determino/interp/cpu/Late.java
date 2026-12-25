package nz.rd.determino.interp.cpu;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * A value that its processor does not have yet: what the program holds meanwhile. Either the value of a load that
 * has not finished, or something worked out from such values (a sum, a comparison), as a processor carries a
 * register that waits on a load through the instructions that only compute. It can be moved, stored and computed
 * with as it is. Whoever needs the value itself (an address, a call, a test that is not predicted) asks {@link #get}.
 */
public final class Late {
    private final Core core;
    /** The load whose value this is; null for a value worked out from others. */
    final Core.Op load;
    /** For a value worked out: from what (values, some of them Late), by which function, named by {@code name} for {@link #state}. */
    private final Object[] from;
    private final Function<Object[], Object> by;
    private final int name;
    /** Whether the value takes two slots of a frame (long, double). */
    public final boolean wide;

    Late(Core core, Core.Op load, boolean wide) {
        this.core = core;
        this.load = load;
        this.from = null;
        this.by = null;
        this.name = 0;
        this.wide = wide;
    }

    private Late(Core core, Object[] from, Function<Object[], Object> by, int name, boolean wide) {
        this.core = core;
        this.load = null;
        this.from = from;
        this.by = by;
        this.name = name;
        this.wide = wide;
    }

    /** The value {@code by} gives for {@code from}, not worked out until needed; at least one of {@code from} is Late. */
    public static Late of(Function<Object[], Object> by, int name, boolean wide, Object... from) {
        for (Object o : from) {
            if (o instanceof Late l) {
                return new Late(l.core, from, by, name, wide);
            }
        }
        throw new IllegalArgumentException("nothing here is late");
    }

    /** The value, if need be as the loads would read now: see {@link Core}. */
    public Object get() {
        if (load != null) {
            return core.need(load);
        }
        Object[] values = new Object[from.length];
        for (int i = 0; i < from.length; i++) {
            values[i] = value(from[i]);
        }
        return by.apply(values);
    }

    /** The value if every load under it has one by now, without asking for one; else null. */
    public Object held() {
        if (load != null) {
            return load.value;
        }
        Object[] values = new Object[from.length];
        for (int i = 0; i < from.length; i++) {
            if (from[i] instanceof Late l) {
                if (!l.has()) {
                    return null;
                }
                values[i] = l.held();
            } else {
                values[i] = from[i];
            }
        }
        return by.apply(values);
    }

    private boolean has() {
        if (load != null) {
            return load.finished || load.guessed;
        }
        for (Object o : from) {
            if (o instanceof Late l && !l.has()) {
                return false;
            }
        }
        return true;
    }

    /** Whether some load under it has not finished and the program has not gone on with a value for it. */
    public boolean unresolved() {
        return pending() != null;
    }

    /** The first load's value under this one that is unresolved, or null. */
    public Late pending() {
        if (load != null) {
            return !load.finished && !load.guessed ? this : null;
        }
        for (Object o : from) {
            if (o instanceof Late l) {
                Late p = l.pending();
                if (p != null) {
                    return p;
                }
            }
        }
        return null;
    }

    /** The place its load reads (of a load's value). */
    public Loc place() {
        return load.loc;
    }

    private void loads(List<Core.Op> into) {
        if (load != null) {
            if (!into.contains(load)) {
                into.add(load);
            }
            return;
        }
        for (Object o : from) {
            if (o instanceof Late l) {
                l.loads(into);
            }
        }
    }

    /**
     * The program goes on as if the value will pass this test, without taking a value: a branch predicted. Once every
     * load under the value has finished, the value must pass, or the run is squashed. {@code key} names the test
     * (see Core.state).
     */
    public void expect(Predicate<Object> test, Object... key) {
        List<Core.Op> loads = new ArrayList<>();
        loads(loads);
        for (Core.Op one : loads) {
            // Asked as each load finishes (its value is set by then); the last one to finish decides.
            core.expect(one, v -> {
                for (Core.Op other : loads) {
                    if (other != one && !other.finished) {
                        return true;
                    }
                }
                return test.test(held());
            }, key);
        }
    }

    public void state(nz.rd.determino.interp.Digest d) {
        if (load != null) {
            core.state(load, d);
            return;
        }
        d.add(name).add(from.length);
        for (Object o : from) {
            if (o instanceof Late l) {
                l.state(d);
            } else {
                d.value(o);
            }
        }
    }

    /** {@code v} itself, or its value if it is not yet known. */
    public static Object value(Object v) {
        return v instanceof Late l ? l.get() : v;
    }
}
