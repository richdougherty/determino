package nz.rd.determino.interp.vm;

/** An object: its class and its fields, by slot. */
public final class Obj extends Ref {
    final Object[] fields;
    /** What the machine keeps for it: for a Class its {@link Klass}, for a Thread its {@link GuestThread}. */
    public Object vmData;

    Obj(Klass klass, long id) {
        super(klass, id);
        this.fields = klass.fieldDefaults.clone();
    }

    public int fieldCount() {
        return fields.length;
    }

    @Override
    public Object peek(int index) {
        Ledger.touched(this, index, false);
        return fields[index];
    }

    @Override
    public void poke(int index, Object value) {
        Ledger.touched(this, index, true);
        fields[index] = value;
    }

    @Override
    public String toString() {
        return klass.name + "@" + Long.toHexString(id);
    }
}
