package examples.machine;
import java.security.SecureRandom;
import java.util.Random;
import java.util.UUID;
public class RunRandomness {
    public static void main(String[] a) throws Exception {
        System.out.println(new Random(42).nextInt() + " " + new Random().nextInt(1000) + " " + Math.random() + " " + new SecureRandom().nextInt(1000) + " " + UUID.randomUUID() + " " + new double[]{1.0}[0]);
    }
}
