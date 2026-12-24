package examples.jdk;
import java.util.SplittableRandom;
import java.util.concurrent.*;
public class ThreadLocalRandoms {
    public static void main(String[] a) throws Exception {
        int[] got = new int[2];
        Thread t1 = new Thread(() -> got[0] = ThreadLocalRandom.current().nextInt(1_000_000)); t1.start(); t1.join();
        Thread t2 = new Thread(() -> got[1] = ThreadLocalRandom.current().nextInt(1_000_000)); t2.start(); t2.join();
        int main = ThreadLocalRandom.current().nextInt(1_000_000);
        SplittableRandom sr = new SplittableRandom(); int s = sr.nextInt(1_000_000);
        System.out.println("t1=" + got[0] + " t2=" + got[1] + " main=" + main + " split=" + s);
    }
}
