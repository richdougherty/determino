package nz.rd.determino.interp.vm;

import nz.rd.determino.interp.cpu.HappensBefore;
import nz.rd.determino.interp.cpu.HappensBefore.Plain;
import nz.rd.determino.interp.cpu.Loc;

/** Which plain accesses are looked at, and what the places are called: those of the program's own code. The JDK has such places on purpose. */
final class Unordered implements HappensBefore.Asker {
    private final Machine vm;

    Unordered(Machine vm) {
        this.vm = vm;
    }

    @Override
    public Plain is(int thread, Loc loc) {
        GuestThread t = vm.threads.get(thread);
        if (t.frames.isEmpty()) {
            return Plain.NOTHING;
        }
        Klass by = t.top().m.owner;
        if (by.name.startsWith("java/util/concurrent/") || by.name.startsWith("java/lang/Thread") || by.name.startsWith("jdk/internal/misc/VM")) {
            return Plain.ORDERS; // ForkJoinPool's queues, ConcurrentSkipListMap, what Thread.getState reads
        }
        if (Look.ofTheJdk(by)) {
            return Plain.NOTHING;
        }
        Klass.Field f = field(loc);
        return (f == null ? loc.base instanceof Arr : !f.isFinal()) ? Plain.ASKED : Plain.NOTHING;
    }

    @Override
    public void unordered(int thread, Loc loc) {
        Klass.Field f = field(loc);
        vm.unordered.add(f != null ? f.owner.name.replaceFirst(".*/", "") + "." + f.name
                : "an element of " + ((Arr) loc.base).klass.name + " in " + vm.threads.get(thread).top().m.owner.name.replaceFirst(".*/", ""));
    }

    private static Klass.Field field(Loc loc) {
        if (loc.base instanceof Obj o) {
            return o.klass.instanceField(loc.index);
        }
        if (loc.base instanceof Klass k) {
            return k.declaredFields().stream().filter(f -> f.isStatic() && f.slot == loc.index).findFirst().orElse(null);
        }
        return null;
    }
}
