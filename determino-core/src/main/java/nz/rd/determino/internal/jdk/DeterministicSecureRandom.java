package nz.rd.determino.internal.jdk;

import java.security.Provider;
import java.security.SecureRandom;
import java.security.SecureRandomSpi;
import java.util.SplittableRandom;

/**
 * The sandbox's {@code SecureRandom}: a real {@link SecureRandom} (so the JDK's TLS, key generation
 * and ciphers accept it) whose bytes come from a stream seeded by the run's seed. The rewriter
 * makes {@code new SecureRandom()}, {@code SecureRandom.getInstance(...)},
 * {@code getInstanceStrong()} and {@code SSLContext.init(.., .., null)} produce one, so a seed
 * replays every "secure" random byte, TLS handshakes included.
 *
 * <p><b>Not secure, by design.</b> Anyone who knows the seed knows every byte. It exists only
 * inside a sandbox, for reproducible tests; {@code getInstanceStrong()} returns one too.
 *
 * <p>Randomness the JDK draws for itself, outside any {@code SecureRandom} the guest can reach,
 * stays real: notably the nonce of ECDSA and RSA-PSS signatures made without an explicit
 * {@code SecureRandom}, as TLS's CertificateVerify is. For TLS that must replay byte for byte, use
 * Ed25519 (or Ed448) certificates, whose signatures are deterministic.
 */
public final class DeterministicSecureRandom extends SecureRandom {
    private static final long serialVersionUID = 1L;

    /** The provider reported by {@link #getProvider()}: some callers log or check its name. */
    public static final Provider PROVIDER =
            new Provider("Determino", "1.0", "Deterministic SecureRandom for sandboxed tests (NOT secure)") {
                private static final long serialVersionUID = 1L;
            };

    private final String algorithm;

    public DeterministicSecureRandom(long seed) {
        this(seed, "DeterminoPRNG");
    }

    public DeterministicSecureRandom(long seed, String algorithm) {
        super(new Engine(seed), PROVIDER);
        this.algorithm = algorithm;
    }

    /** What makes the bytes, for a {@link SecureRandom} of another class. */
    public static SecureRandomSpi spi(long seed) {
        return new Engine(seed);
    }

    @Override
    public String getAlgorithm() {
        return algorithm;
    }

    @Override
    public String toString() {
        return "DeterministicSecureRandom(" + algorithm + ", NOT secure)";
    }

    /** SplittableRandom's stream; {@code setSeed} mixes the given bytes in, deterministically. */
    static final class Engine extends SecureRandomSpi {
        private static final long serialVersionUID = 1L;
        private SplittableRandom random;

        Engine(long seed) {
            this.random = new SplittableRandom(seed);
        }

        @Override
        protected synchronized void engineSetSeed(byte[] seed) {
            long mix = random.nextLong();
            for (byte b : seed) {
                mix = mix * 31 + b;
            }
            random = new SplittableRandom(mix);
        }

        @Override
        protected synchronized void engineNextBytes(byte[] bytes) {
            random.nextBytes(bytes);
        }

        @Override
        protected synchronized byte[] engineGenerateSeed(int numBytes) {
            byte[] seed = new byte[numBytes];
            random.nextBytes(seed);
            return seed;
        }
    }
}
