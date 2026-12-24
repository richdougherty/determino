package nz.rd.determino.internal.engine;

/**
 * A run of values a thread's loops carried from one turn to the next ({@link Ctx#carry}), in order: each a primitive's
 * bits or a reference, compared by identity. Bounded: past {@code max} values ({@link Engine.Loops#carried}) it keeps
 * only that it ran over, so a long loop costs nothing more; two runs compare by what they kept and whether each ran
 * over ({@link #same}), or, for a loop's own values ({@link #sameWhole}), never match once either ran over.
 */
final class Carried {
    private final int max;
    /** In {@link #refs}, for an entry that is a primitive's bits. */
    private static final Object BITS = new Object();

    private long[] bits = new long[8];
    private Object[] refs = new Object[8];
    private int size;
    private boolean over;

    Carried(int max) {
        this.max = max;
    }

    void bits(long value) {
        if (room()) {
            refs[size] = BITS;
            bits[size++] = value;
        }
    }

    void ref(Object value) {
        if (room()) {
            refs[size] = value;
            bits[size++] = 0;
        }
    }

    /** Each of {@code other}'s values, in order. */
    void add(Carried other) {
        for (int i = 0; i < other.size; i++) {
            if (room()) {
                refs[size] = other.refs[i];
                bits[size++] = other.bits[i];
            }
        }
        over |= other.over;
    }

    private boolean room() {
        if (size == max) {
            over = true;
            return false;
        }
        if (size == bits.length) {
            bits = java.util.Arrays.copyOf(bits, size * 2);
            refs = java.util.Arrays.copyOf(refs, size * 2);
        }
        return true;
    }

    boolean same(Carried other) {
        if (size != other.size || over != other.over) {
            return false;
        }
        for (int i = 0; i < size; i++) {
            if (refs[i] != other.refs[i] || bits[i] != other.bits[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * As {@link #same}, but false if either ran over: a loop whose own values didn't all fit may have moved on in one
     * not kept, so it is never taken to have come round to where it was.
     */
    boolean sameWhole(Carried other) {
        return !over && !other.over && same(other);
    }

    /** Whether it ran over. */
    boolean over() {
        return over;
    }

    /** The values, for a report: a primitive's bits as a number, a reference as its class's name. */
    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < size; i++) {
            sb.append(i == 0 ? "" : ", ")
                    .append(
                            refs[i] == BITS
                                    ? Long.toString(bits[i])
                                    : refs[i] == null
                                            ? "null"
                                            : "a " + refs[i].getClass().getSimpleName());
        }
        return sb.append(over ? ", ... (more than " + max + ")]" : "]").toString();
    }

    void set(Carried other) {
        clear();
        add(other);
    }

    void clear() {
        java.util.Arrays.fill(refs, 0, size, null); // Holds nothing of the program's past its loop.
        size = 0;
        over = false;
    }
}
