package nz.rd.determino.interp.cpu;

/** One place in memory: a holder (an object, an array, a class's statics, a runtime cell) and an index in it. */
public final class Loc {
    /** What holds places. The holder's own content is the memory as its latest write left it. */
    public interface Holder {
        Object peek(int index);

        void poke(int index, Object value);
    }

    public final Holder base;
    public final int index;
    /**
     * 0: the whole place. 1, 2: the low and the high 32 bits of a place that holds a long or a double, as places of
     * their own, for a processor that reads and writes such a value as two words. Their content is an int.
     */
    public final int half;

    public Loc(Holder base, int index) {
        this(base, index, 0);
    }

    private Loc(Holder base, int index, int half) {
        this.base = base;
        this.index = index;
        this.half = half;
    }

    public Loc low() {
        return new Loc(base, index, 1);
    }

    public Loc high() {
        return new Loc(base, index, 2);
    }

    /** Whether the two are the same variable or one is a word of the other. */
    public boolean overlaps(Loc o) {
        return o.base == base && o.index == index && (o.half == half || o.half == 0 || half == 0);
    }

    /** The whole variable this is, or is a word of. */
    public Loc variable() {
        return half == 0 ? this : new Loc(base, index, 0);
    }

    /** What this place holds when its variable holds {@code whole}. */
    public Object of(Object whole) {
        if (half == 0) {
            return whole;
        }
        long bits = bits(whole);
        return (int) (half == 1 ? bits : bits >>> 32);
    }

    /** What the variable holds after {@code v} is stored to this place, having held {@code whole}. */
    public Object over(Object whole, Object v) {
        if (half == 0) {
            return v;
        }
        long bits = bits(whole), word = (Integer) v & 0xFFFFFFFFL;
        bits = half == 1 ? (bits & 0xFFFFFFFF00000000L) | word : (bits & 0xFFFFFFFFL) | (word << 32);
        return whole instanceof Double ? (Object) Double.longBitsToDouble(bits) : (Object) bits;
    }

    public Object peek() {
        Object whole = base.peek(index);
        if (half == 0) {
            return whole;
        }
        long bits = bits(whole);
        return (int) (half == 1 ? bits : bits >>> 32);
    }

    public void poke(Object v) {
        if (half == 0) {
            base.poke(index, v);
            return;
        }
        Object whole = base.peek(index);
        long bits = bits(whole), word = (Integer) v & 0xFFFFFFFFL;
        bits = half == 1 ? (bits & 0xFFFFFFFF00000000L) | word : (bits & 0xFFFFFFFFL) | (word << 32);
        base.poke(index, whole instanceof Double ? (Object) Double.longBitsToDouble(bits) : (Object) bits);
    }

    private static long bits(Object whole) {
        return whole instanceof Double d ? Double.doubleToRawLongBits(d) : (Long) whole;
    }

    /** A long or double from its two words, of the kind that {@code like} is. */
    public static Object whole(int low, int high, Object like) {
        long bits = ((long) high << 32) | (low & 0xFFFFFFFFL);
        return like instanceof Double ? (Object) Double.longBitsToDouble(bits) : (Object) bits;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Loc l && l.base == base && l.index == index && l.half == half;
    }

    @Override
    public int hashCode() {
        return (System.identityHashCode(base) * 31 + index) * 3 + half;
    }

    /** A place of the runtime's own: a monitor's word, a thread's permit. */
    public static final class Cell implements Holder {
        private Object value = 0;
        /** A name that is the same in every run of a program, given by whoever owns the cell. */
        public long id;

        @Override
        public Object peek(int index) {
            return value;
        }

        @Override
        public void poke(int index, Object v) {
            value = v;
        }

        public Loc loc() {
            return new Loc(this, 0);
        }
    }
}
