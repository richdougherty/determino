import java.util.concurrent.atomic.AtomicLong;

/** A plain store, and a loop round a compare-and-set that can't be done before it. */
public class PutOff {
    static final AtomicLong tickets = new AtomicLong();
    static int plain;
    static int after;

    static void goes() {
        plain = 1;
        tickets.getAndAdd(1);
        after = 1;
    }

    public static void main(String[] args) throws Exception {
        tickets.getAndAdd(1);
        Thread a = new Thread(PutOff::goes);
        a.start();
        a.join();
        System.out.println(plain + after + tickets.get());
    }
}
