import java.time.Instant;

/** A lease of 30 seconds by the wall clock, and ids made of the time. */
public class Lease {
    static long until, last;

    static void take() { until = System.currentTimeMillis() + 30_000; }

    static boolean isMine() { return System.currentTimeMillis() < until; }

    static long id() {
        long now = Instant.now().toEpochMilli();
        return last = now > last ? now : last + 1;
    }

    static long simpleId() { return System.currentTimeMillis(); }

    public static void main(String[] args) throws Exception {
        take();
        Thread.sleep(1000);
        System.out.println(isMine() ? "mine" : "lost");
        long first = id();
        Thread.sleep(1000);
        System.out.println("careful ids grow: " + (id() > first));
        first = simpleId();
        Thread.sleep(1000);
        System.out.println("simple ids grow: " + (simpleId() > first));
    }
}
