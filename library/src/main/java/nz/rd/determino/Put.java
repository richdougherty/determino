package nz.rd.determino;

import java.util.List;
import java.util.function.Supplier;
import nz.rd.determino.interp.vm.Look;
import nz.rd.determino.interp.vm.Machine;

/** Something that was changed in memory from outside, before a step of a run. */
record Put(int step, String className, String path, Object value) {
    Put at(int step) {
        return new Put(step, className, path, value);
    }

    void into(Machine vm) {
        Look.put(vm, className, path, value);
    }

    @Override
    public String toString() {
        return className.substring(className.lastIndexOf('.') + 1) + "." + path + " was set to " + (value instanceof String s ? "\"" + s + "\"" : value);
    }

    /** {@code by} (or null) looks on at a run in which these are done, and sees them done. */
    static Machine.Watch before(List<Put> puts, Machine.Watch by) {
        if (puts.isEmpty()) {
            return by;
        }
        return new Machine.Watch() {
            private int now;

            @Override
            public void before(Machine vm, Supplier<List<Look.Option>> could) {
                for (Put p : puts) {
                    if (p.step == now) {
                        p.into(vm);
                    }
                }
                now++;
                if (by != null) {
                    by.before(vm, could);
                }
            }

            @Override
            public void after(Machine vm) {
                if (by != null) {
                    by.after(vm);
                }
            }
        };
    }
}
