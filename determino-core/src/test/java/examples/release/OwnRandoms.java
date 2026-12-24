package examples.release;

import java.net.InetSocketAddress;
import java.security.SecureRandom;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

/** Classes of the program's on JDK classes whose constructors ask the host for something, and those made by reflection. */
public final class OwnRandoms {
    private OwnRandoms() {}

    static class Seeded extends SecureRandom {
        private static final long serialVersionUID = 1L;

        Seeded() {}

        Seeded(byte[] seed) {
            super(seed);
        }
    }

    /** Numbers from a subclass of {@code SecureRandom}. */
    public static String subclass() {
        return new Seeded().nextLong() + " " + new Seeded(new byte[] {1}).nextLong();
    }

    /** Numbers from generators made by reflection without a seed, and from one with. */
    public static String reflection() throws ReflectiveOperationException {
        return SecureRandom.class.getConstructor().newInstance().nextLong()
                + " " + SecureRandom.class.getConstructor(byte[].class).newInstance(new byte[] {1}).nextLong()
                + " " + Random.class.getConstructor().newInstance().nextLong()
                + " " + SplittableRandom.class.getConstructor().newInstance().nextLong()
                + " " + (Random.class.getConstructor(long.class).newInstance(5L).nextLong() == new Random(5).nextLong());
    }

    static class Address extends InetSocketAddress {
        private static final long serialVersionUID = 1L;

        Address(String host, int port) {
            super(host, port);
        }
    }

    public static String address() {
        return new Address("localhost", 80) + " " + new Address("db", 5432).equals(new InetSocketAddress("db", 5432));
    }

    /** Generators and threads made through references to their constructors. */
    public static String constructorReferences() {
        Supplier<Random> random = Random::new;
        Supplier<SecureRandom> secure = SecureRandom::new;
        Function<byte[], SecureRandom> seeded = SecureRandom::new;
        Supplier<SplittableRandom> splittable = SplittableRandom::new;
        Supplier<Thread> thread = Thread::new;
        return random.get().nextLong()
                + " " + secure.get().nextLong()
                + " " + seeded.apply(new byte[] {1}).nextLong()
                + " " + splittable.get().nextLong()
                + " " + thread.get().getName();
    }

    public static String addressReference() {
        BiFunction<String, Integer, InetSocketAddress> address = InetSocketAddress::new;
        return address.apply("db", 5432).equals(new InetSocketAddress("db", 5432)) + " " + address.apply("localhost", 80);
    }
}
