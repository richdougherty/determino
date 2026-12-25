package nz.rd.determino.interp.os;

/**
 * The operating system's random bytes (what /dev/urandom or the like gives a SecureRandom).
 *
 * <p>They are a stream fixed by a seed (-Dinterp.entropy=N, 0 if not given), not a choice of the chooser's. Why: a
 * choice is for a fact a search should try each way, and of random bytes there are too many ways to try and, for
 * nearly every program, no branch that depends on which; a fixed stream keeps a run repeatable and its temporary
 * files' names the same each time. A program whose behaviour does depend on the bytes is run again with other seeds.
 * The stream is shared: which thread draws first is the schedule's, so a draw is a scheduled step.
 */
public final class Entropy {
    private long state;

    public Entropy(long seed) {
        this.state = seed;
    }

    /** The next 64 bits: a counter stepped by an odd constant and then mixed (the "splitmix" construction). */
    public long nextLong() {
        long z = state += 0x9E3779B97F4A7C15L;
        z = (z ^ z >>> 30) * 0xBF58476D1CE4E5B9L;
        z = (z ^ z >>> 27) * 0x94D049BB133111EBL;
        return z ^ z >>> 31;
    }

    public byte[] bytes(int count) {
        byte[] out = new byte[count];
        long word = 0;
        for (int i = 0; i < count; i++) {
            if (i % 8 == 0) {
                word = nextLong();
            }
            out[i] = (byte) (word >>> 8 * (i % 8));
        }
        return out;
    }

    public void state(nz.rd.determino.interp.Digest d) {
        d.named("stream at").add(state);
    }
}
