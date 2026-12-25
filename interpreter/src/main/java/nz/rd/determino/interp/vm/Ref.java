package nz.rd.determino.interp.vm;

import nz.rd.determino.interp.cpu.Loc;

/** Something on the heap: an object or an array. Its content is memory; who may read what of it, and when, is the processor's. */
public abstract sealed class Ref implements Loc.Holder permits Obj, Arr {
    public final Klass klass;
    /** Stable over runs of one program: the thread that made it, and which of its allocations it was. */
    public final long id;
    Monitor monitor;
    int hash;

    Ref(Klass klass, long id) {
        this.klass = klass;
        this.id = id;
    }
}
