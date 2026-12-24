package examples.adversarial;
import java.util.concurrent.atomic.AtomicInteger;
public class AtomicIncrementExact {
    static final AtomicInteger c = new AtomicInteger();
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { c.incrementAndGet(); c.incrementAndGet(); });
        t.start(); c.incrementAndGet(); c.incrementAndGet(); t.join();
        System.out.println("" + c);
    }
}
