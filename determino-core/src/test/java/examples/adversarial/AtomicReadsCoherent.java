package examples.adversarial;
import java.util.concurrent.atomic.AtomicInteger;
// CoRR through a get then a plain read after: atomic read must be coherent with plain
public class AtomicReadsCoherent {
    static AtomicInteger a = new AtomicInteger(); static int r1, r2;
    public static void main(String[] args) throws Exception {
        Thread t = new Thread(() -> { r1 = a.get(); r2 = a.get(); });
        t.start(); a.set(1); a.set(2); t.join();
        System.out.println(r1 + " " + r2);
    }
}
