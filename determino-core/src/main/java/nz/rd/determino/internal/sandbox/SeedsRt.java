package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Rt.ctx;

import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;

/**
 * Hooks for what a JVM makes up, which a run must make the same every time: random seeds ({@code new Random()},
 * {@code SecureRandom}, {@code UUID.randomUUID}, {@code Math.random}) and identity hashes, from the run's own sequences
 * ({@link Seeds}, {@link Names}).
 */
public final class SeedsRt {
    private SeedsRt() {}

    /**
     * An identity hash that is the same in every run that reaches the object the same way: from its name. Not a
     * step: nothing shared is read. Off a run's threads (nothing of the run should be there), the JVM's own.
     */
    @InsteadOf(value = "java.lang.System.identityHashCode", in = InsteadOf.Code.ALL)
    public static int identityHashCode(Object o) {
        Ctx c = Engine.current();
        if (o == null) {
            return 0;
        }
        o = SeamsRt.crossedValue(o); // A value that crossed a seam is the value it stands for.
        return c == null ? System.identityHashCode(o) : Machine.of(c).names.identityHash(c, o);
    }

    /**
     * The salt that orders the run's own {@code Set.of} and {@code Map.of} (the copy of {@code ImmutableCollections}),
     * fixed by the scenario as the host's is by its JVM: the same in every run of a scenario, varied by its hash salt.
     */
    public static long immutablesSalt() {
        Ctx c = Engine.current();
        long base = c == null ? 0 : Machine.of(c).seeds.randomSeedBase();
        return (int) ((0x243F_6A88_85A3_08D3L * base) >> 16) & 0xFFFF_FFFFL;
    }

    /** Whether the run's {@code Set.of} and {@code Map.of} iterate backwards, as {@link #immutablesSalt} says. */
    public static boolean immutablesReverse() {
        return (immutablesSalt() & 1) == 0;
    }

    /** Which thread gets which seed goes by the order they ask in, so asking is a step. */
    private static final Op TAKEN = Op.change("take a seed", "the run's seeds");

    /** A seed for {@code new Random()}: the run's own sequence, the same in every run. */
    public static long randomSeed() {
        Ctx c = ctx();
        Machine.of(c).share(c, TAKEN);
        return Machine.of(c).seeds.randomSeed();
    }

    /** A seed for {@code new SecureRandom(seed)}: the run's sequence and the program's bytes, read from memory. */
    public static long randomSeedFrom(byte[] seed) {
        CrossingsRt.all();
        return randomSeed() ^ java.util.Arrays.hashCode(seed) * 0x9E3779B97F4A7C15L;
    }

    /** What makes the bytes of a program's subclass of {@code SecureRandom}, for its {@code super()}. */
    public static java.security.SecureRandomSpi secureRandomSpi() {
        return nz.rd.determino.internal.jdk.DeterministicSecureRandom.spi(randomSeed());
    }

    /** As {@link #secureRandomSpi}, for {@code super(seed)}. */
    public static java.security.SecureRandomSpi secureRandomSpiFrom(byte[] seed) {
        return nz.rd.determino.internal.jdk.DeterministicSecureRandom.spi(randomSeedFrom(seed));
    }

    public static java.security.Provider secureRandomProvider() {
        return nz.rd.determino.internal.jdk.DeterministicSecureRandom.PROVIDER;
    }

    /**
     * The constructor to call for {@code c}, called by reflection: of a generator of the JDK's that takes its seed from
     * the host, the one that is given a seed ({@link #seedArguments}).
     */
    public static java.lang.reflect.Constructor<?> seeded(java.lang.reflect.Constructor<?> c) {
        if (c == null) {
            return null;
        }
        Class<?> made = c.getDeclaringClass();
        String refused = JdkRefusals.of(c);
        if (refused != null) {
            Rt.unsupported(refused);
        }
        ClassesRt.initialiseReflected(made);
        boolean secure = made == java.security.SecureRandom.class;
        if (!secure && made != java.util.Random.class && made != java.util.SplittableRandom.class
                || !(c.getParameterCount() == 0 || secure && c.getParameterTypes()[0] == byte[].class)) {
            return c;
        }
        try {
            return (secure ? nz.rd.determino.internal.jdk.DeterministicSecureRandom.class : made)
                    .getConstructor(long.class);
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    /** The arguments for {@code c}, which {@link #seeded} gave, called with {@code args}. */
    public static Object[] seedArguments(java.lang.reflect.Constructor<?> c, Object[] args) {
        boolean secure =
                c != null && c.getDeclaringClass() == nz.rd.determino.internal.jdk.DeterministicSecureRandom.class;
        if (!secure
                && !(c != null
                        && (args == null || args.length == 0)
                        && c.getParameterCount() == 1
                        && (c.getDeclaringClass() == java.util.Random.class
                                || c.getDeclaringClass() == java.util.SplittableRandom.class))) {
            return args;
        }
        return new Object[] {
            args != null && args.length == 1 && args[0] instanceof byte[] seed ? randomSeedFrom(seed) : randomSeed()
        };
    }

    /** {@code SecureRandom.getInstance(..)}: the run's deterministic one (not secure: for tests). */
    public static java.security.SecureRandom secureRandom() {
        return new nz.rd.determino.internal.jdk.DeterministicSecureRandom(randomSeed());
    }

    /** {@code RandomGenerator.getDefault()}, seeded from the run's sequence. */
    @InsteadOf(value = "java.util.random.RandomGenerator.getDefault", in = InsteadOf.Code.ALL)
    public static java.util.random.RandomGenerator defaultGenerator() {
        return generatorFrom(java.util.random.RandomGeneratorFactory.getDefault());
    }

    /** {@code RandomGenerator.of(name)}, seeded from the run's sequence. */
    @InsteadOf(value = "java.util.random.RandomGenerator.of", in = InsteadOf.Code.ALL)
    public static java.util.random.RandomGenerator generatorOf(String name) {
        return generatorFrom(java.util.random.RandomGeneratorFactory.of(name));
    }

    // RandomGenerator.LeapableGenerator.of(name) and the like, seeded from the run's sequence.

    @InsteadOf(value = "java.util.random.RandomGenerator$StreamableGenerator.of", in = InsteadOf.Code.ALL)
    public static java.util.random.RandomGenerator.StreamableGenerator ofStreamable(String name) {
        return generatorOf(name) instanceof java.util.random.RandomGenerator.StreamableGenerator g
                ? g
                : java.util.random.RandomGenerator.StreamableGenerator.of(name); // The JDK's own complaint.
    }

    @InsteadOf(value = "java.util.random.RandomGenerator$SplittableGenerator.of", in = InsteadOf.Code.ALL)
    public static java.util.random.RandomGenerator.SplittableGenerator ofSplittable(String name) {
        return generatorOf(name) instanceof java.util.random.RandomGenerator.SplittableGenerator g
                ? g
                : java.util.random.RandomGenerator.SplittableGenerator.of(name); // The JDK's own complaint.
    }

    @InsteadOf(value = "java.util.random.RandomGenerator$JumpableGenerator.of", in = InsteadOf.Code.ALL)
    public static java.util.random.RandomGenerator.JumpableGenerator ofJumpable(String name) {
        return generatorOf(name) instanceof java.util.random.RandomGenerator.JumpableGenerator g
                ? g
                : java.util.random.RandomGenerator.JumpableGenerator.of(name); // The JDK's own complaint.
    }

    @InsteadOf(value = "java.util.random.RandomGenerator$LeapableGenerator.of", in = InsteadOf.Code.ALL)
    public static java.util.random.RandomGenerator.LeapableGenerator ofLeapable(String name) {
        return generatorOf(name) instanceof java.util.random.RandomGenerator.LeapableGenerator g
                ? g
                : java.util.random.RandomGenerator.LeapableGenerator.of(name); // The JDK's own complaint.
    }

    @InsteadOf(value = "java.util.random.RandomGenerator$ArbitrarilyJumpableGenerator.of", in = InsteadOf.Code.ALL)
    public static java.util.random.RandomGenerator.ArbitrarilyJumpableGenerator ofArbitrarilyJumpable(String name) {
        return generatorOf(name) instanceof java.util.random.RandomGenerator.ArbitrarilyJumpableGenerator g
                ? g
                : java.util.random.RandomGenerator.ArbitrarilyJumpableGenerator.of(name); // The JDK's own complaint.
    }

    /** {@code factory.create()}: the JDK seeds it from the host's clock and a counter of the JVM's. */
    @InsteadOf(value = "java.util.random.RandomGeneratorFactory#create", in = InsteadOf.Code.ALL)
    public static java.util.random.RandomGenerator generatorFrom(java.util.random.RandomGeneratorFactory<?> factory) {
        return factory.name().equals("SecureRandom") ? secureRandom() : factory.create(randomSeed());
    }

    /** {@code SecureRandom.getSeed(n)}: bytes from the run's sequence, the same in every run. */
    @InsteadOf("java.security.SecureRandom.getSeed")
    public static byte[] secureRandomGetSeed(int n) {
        if (n < 0) {
            throw new IllegalArgumentException("numBytes cannot be negative");
        }
        return secureRandom().generateSeed(n);
    }

    /** A version-4 UUID from the run's sequence. */
    @InsteadOf(value = "java.util.UUID.randomUUID", in = InsteadOf.Code.ALL)
    public static java.util.UUID randomUUID() {
        long hi = (randomSeed() & ~0xF000L) | 0x4000L;
        long lo = (randomSeed() & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
        return new java.util.UUID(hi, lo);
    }

    @InsteadOf(value = {"java.lang.Math.random", "java.lang.StrictMath.random"}, in = InsteadOf.Code.ALL)
    public static double mathRandom() {
        Ctx c = ctx();
        Machine.of(c).share(c, TAKEN);
        return Machine.of(c).seeds.mathRandom();
    }

    /** {@link #hashCode}, of {@code Enum}'s method called by reflection or a handle: of an enum, or an exception as the JVM's. */
    public static int enumsHashCode(Enum<?> e) {
        return hashCode(e);
    }

    /**
     * {@code o.hashCode()} from rewritten code: the object's own, unless its class hashes by identity (Object's,
     * Enum's, Class's or ScopedValue's hashCode) or by its parts' ({@link HashOfParts}), when it is the sandbox's, the same in every run. On null it throws, as the call does
     * ({@code ConcurrentHashMap.get(null)} relies on it).
     */
    public static int hashCode(Object o) {
        if (o == null) {
            Ctx c = Engine.current();
            if (c != null) {
                throw Machine.of(c).nulls().call("hashCode", "()I");
            }
            throw new NullPointerException("Cannot invoke \"Object.hashCode()\" because the receiver is null");
        }
        JdkCallsRt.hashReads(o);
        return switch (HASHED.get(o.getClass())) {
            case ITS_OWN -> o.hashCode();
            case BY_IDENTITY -> identityHashCode(o);
            case BY_PARTS -> Engine.current() == null ? o.hashCode() : HashOfParts.hash(o);
        };
    }

    /** {@code Objects.hashCode(o)}: {@link #hashCode}, and 0 for null. */
    @InsteadOf(value = "java.util.Objects.hashCode", in = InsteadOf.Code.ALL)
    public static int objectsHashCode(Object o) {
        return o == null ? 0 : hashCode(o);
    }

    /** Whether objects of {@code c} hash by identity, and so are equal to themselves alone. */
    static boolean hashesByIdentity(Class<?> c) {
        return HASHED.get(c) == Hashed.BY_IDENTITY;
    }

    private enum Hashed {
        ITS_OWN,
        BY_IDENTITY,
        BY_PARTS
    }

    private static final ClassValue<Hashed> HASHED = new ClassValue<>() {
        @Override
        protected Hashed computeValue(Class<?> c) {
            if (HashOfParts.covers(c)) {
                return Hashed.BY_PARTS;
            }
            try {
                Class<?> declaring = c.getMethod("hashCode").getDeclaringClass();
                // A ScopedValue's is the next of a sequence that the whole JVM shares.
                return declaring == Object.class
                                || declaring == Enum.class
                                || declaring.getName().equals("java.lang.ScopedValue")
                        ? Hashed.BY_IDENTITY
                        : Hashed.ITS_OWN;
            } catch (NoSuchMethodException e) {
                return Hashed.BY_IDENTITY; // An interface's or an array's: Object's.
            }
        }
    };

    /** {@code SSLContext.init(km, tm, null)}: the run's SecureRandom, not the JDK's default. */
    @InsteadOf("javax.net.ssl.SSLContext#init")
    public static void sslContextInit(
            javax.net.ssl.SSLContext context,
            javax.net.ssl.KeyManager[] km,
            javax.net.ssl.TrustManager[] tm,
            java.security.SecureRandom random)
            throws java.security.KeyManagementException {
        CrossingsRt.arrays();
        context.init(
                km,
                tm,
                random != null
                        ? random
                        : new nz.rd.determino.internal.jdk.DeterministicSecureRandom(
                                randomSeed(), "DeterminoPRNG (for SSLContext)"));
    }
}
