package nz.rd.determino.internal.sandbox;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.internal.engine.Ctx;

/**
 * Load buffering, the part the JMM and ARM share. A <em>promise</em> is a value read before it is written: a plain
 * read of a field may return a constant that some store in a class the run has loaded writes to that field
 * ({@link Sites#constants}; never one that only an earlier run loaded, so a run is the same however many came
 * before it), and the run is an execution of the program only if another thread then makes that write, in a way the model accepts as the write the read saw. What each model checks is its own
 * ({@link Arm}: views; {@link Jmm}: clocks and {@link Order}; {@link NonMca}: views and {@link Order}); under both, what a write depends on comes from
 * {@link WriteDependencies}, and a run that ends with a promise not kept is discarded.
 *
 * <p>The choice is made before the read's step, not in it. A read that is promised its value changes its location
 * (a later read there, by anyone, may return the promise), and a step has to say what it changes when it is
 * taken: so the thread first chooses, as the last thing its previous step does, and then takes a read that says
 * which kind it is. Between the two another thread may step; the read then makes the promise as things stand.
 */
final class Promises {
    /** How many promises a run may make: each is a bit of a long. */
    static final int MAX = 62;

    /**
     * How many of the run's steps a promise may stay open. A load scheduled late runs within the few hundred
     * instructions that a processor has in hand, so a write so much later is none that it could read. Without an end to
     * it, a run whose threads polled, or went on for ever on what the read gave them, went on to its step limit, only to
     * be discarded.
     */
    static final long PATIENCE = 10_000;

    private Promises() {}

    /**
     * What each promise kept so far is ordered after, for the models that track it as sets of promises ({@link Jmm},
     * {@link NonMca}). A write that keeps a promise mustn't come after a read of it. Whether it does can go by way of
     * other promises: in {@code r1 = x; y = r1 || r2 = y; x = r2} with both reads promised 1, y's write is after x's
     * promise and x's after y's, so whichever write comes second would close a circle, a value out of thin air, though
     * neither derives from the promise it keeps.
     */
    static final class Order {
        /** By promise number, the promises it is ordered after, as bits, and those they are: closed. */
        private final long[] after = new long[MAX];

        /** {@code promises}, and those the kept ones among them are ordered after. */
        long closure(long promises) {
            long all = promises;
            for (long rest = promises; rest != 0; rest &= rest - 1) {
                all |= after[Long.numberOfTrailingZeros(rest)];
            }
            return all;
        }

        /** The promise {@code bit} is kept by a write ordered after {@code promises}: so is it, and all ordered after it. */
        void kept(long bit, long promises) {
            long now = closure(promises);
            after[Long.numberOfTrailingZeros(bit)] = now;
            for (int i = 0; i < MAX; i++) {
                if ((after[i] & bit) != 0) {
                    after[i] |= now;
                }
            }
        }
    }

    /**
     * Which of {@code promisable} the read of {@code describe} is to be promised: 0 for none (the usual), else one more
     * than its index. {@code offered} is how many reads of the run were offered one before.
     */
    static int choose(Ctx ctx, String describe, List<Object> promisable, int offered) {
        List<String> options = new ArrayList<>(promisable.size() + 1);
        options.add("what is there");
        for (Object c : promisable) {
            options.add(c + ", not written yet");
        }
        return ctx.choose("read of " + describe, options, chance(offered));
    }

    /**
     * The chance that a random run takes a promise, after {@code offered} others it might have taken. Most promises
     * aren't kept, and one that isn't discards the run. At the same chance for every read, a run that offers hundreds
     * is discarded nearly always, and random runs find nothing in a long program. As the chance falls here, about one
     * run in three takes none however long it is, while a short one takes them as often as before.
     */
    static double chance(int offered) {
        return 0.1 / Math.max(1, offered - 3);
    }
}
