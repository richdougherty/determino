package examples.env;

import java.nio.file.Files;
import java.util.HexFormat;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;

/** What a run gives out in turn, taken by two threads at once; and random values made by the JDK's own code. */
public class Randoms {
    /** What two threads get from {@code c}, in the threads' order. */
    private static String two(Callable<Object> c) throws Exception {
        Object[] got = new Object[2];
        Thread[] threads = new Thread[2];
        for (int i = 0; i < 2; i++) {
            int at = i;
            threads[i] = new Thread(() -> {
                try {
                    got[at] = c.call();
                } catch (Exception e) {
                    got[at] = e;
                }
            });
            threads[i].start();
        }
        for (Thread t : threads) {
            t.join();
        }
        return got[0] + " " + got[1];
    }

    public static String temporaryFiles() throws Exception {
        return two(() -> Files.createTempFile("a", ""));
    }

    public static String randoms() throws Exception {
        return two(() -> new Random().nextInt(100));
    }

    public static String mathRandoms() throws Exception {
        return two(() -> (int) (Math.random() * 100));
    }

    public static String uuids() throws Exception {
        return two(() -> UUID.randomUUID().toString().substring(0, 4));
    }

    /** A secret key, whose bytes come from a SecureRandom the JDK's crypto provider keeps for the JVM. */
    public static String secretKey() throws Exception {
        return hex(KeyGenerator.getInstance("AES").generateKey().getEncoded());
    }

    /** A nonce, from a SecureRandom the cipher makes for itself. */
    public static String nonce() throws Exception {
        Cipher c = Cipher.getInstance("ChaCha20-Poly1305");
        c.init(Cipher.ENCRYPT_MODE, new javax.crypto.spec.SecretKeySpec(new byte[32], "ChaCha20"));
        return hex(c.getIV());
    }

    public static String generators() {
        return RandomGenerator.getDefault().nextInt() + " "
                + RandomGenerator.of("L64X128MixRandom").nextInt() + " "
                + RandomGeneratorFactory.of("Xoshiro256PlusPlus").create().nextInt() + " "
                + (int) (StrictMath.random() * 1000);
    }

    /** Generators by what else they can do, and one that can't do it. */
    public static String generatorsByKind() {
        String wrong;
        try {
            wrong = "" + RandomGenerator.SplittableGenerator.of("Xoshiro256PlusPlus");
        } catch (IllegalArgumentException e) {
            wrong = "refused";
        }
        return RandomGenerator.LeapableGenerator.of("Xoshiro256PlusPlus").nextInt() + " "
                + RandomGenerator.JumpableGenerator.of("Xoroshiro128PlusPlus").nextInt() + " "
                + RandomGenerator.StreamableGenerator.of("Xoshiro256PlusPlus").nextInt() + " "
                + RandomGenerator.SplittableGenerator.of("L64X128MixRandom").nextInt() + " " + wrong;
    }

    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }
}
