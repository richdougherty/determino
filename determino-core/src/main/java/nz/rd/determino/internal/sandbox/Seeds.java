package nz.rd.determino.internal.sandbox;

import java.security.SecureRandom;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Random;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.jdk.DeterministicSecureRandom;

/**
 * The run's randomness: a sequence of seeds fixed by the scenario (its hash salt varies it), and the random sources
 * made from them that stand in for the host's ({@code Math.random}, the JDK's default {@code SecureRandom}, the order
 * of immutable collections).
 */
final class Seeds {
    private final Machine machine;
    private long seeds;
    private Random mathRandom;
    /** What the JDK's own default SecureRandom draws from on the run's threads (see HostAgent). */
    private SecureRandom hostSecureRandom;
    /** The host's immutable collections that came back from the JDK, made the run's. */
    private final Map<Object, Object> fromHost = new IdentityHashMap<>();

    Seeds(Machine machine) {
        this.machine = machine;
    }

    /** The order of the run's immutable collections. */
    private long salt() {
        return machine.config.options().hashSalt();
    }

    /** A seed for orders the run fixes once, without taking from {@link #randomSeed()}'s sequence. */
    long randomSeedBase() {
        return salt() * 0x632BE59BD9B4E019L ^ 0x5DEECE66DL;
    }

    /** The run's next seed: a sequence fixed by the scenario (its hash salt varies it too). */
    long randomSeed() {
        long z = (++seeds + salt() * 0x632BE59BD9B4E019L) * 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    double mathRandom() {
        if (mathRandom == null) {
            mathRandom = new Random(randomSeed());
        }
        return mathRandom.nextDouble();
    }

    private static final Op DRAWN = Op.change("draw from the JDK's SecureRandom", "the JDK's SecureRandom");

    /**
     * The JDK's default SecureRandom on the run's threads: one for the run. Which thread draws first can be seen, but the
     * JDK may draw with locks of its own held, so it is no step: a search is told.
     */
    SecureRandom hostSecureRandom() {
        machine.engine().unseen(DRAWN);
        if (hostSecureRandom == null) {
            hostSecureRandom = new DeterministicSecureRandom(randomSeedBase() ^ 0x7E5L, "DeterminoPRNG (JDK default)");
        }
        return hostSecureRandom;
    }

    /**
     * A host {@code Set.of}/{@code Map.of} the JDK's own code returned, salted per host JVM, made the run's by
     * {@code made} (the run's copy of Set.of: {@code SeamsRt}), once per value.
     */
    Object fromHost(Object o, java.util.function.UnaryOperator<Object> made) {
        return fromHost.computeIfAbsent(o, made);
    }
}
