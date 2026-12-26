import java.util.concurrent.locks.LockSupport;

/** One wait of a second, and how long it took, in milliseconds. */
public class Parks {
    public static void main(String[] args) throws Exception {
        Object o = new Object();
        long until = System.currentTimeMillis() + 1000, from = System.nanoTime();
        switch (args[0]) {
            case "park" -> LockSupport.parkNanos(1_000_000_000);
            case "until" -> LockSupport.parkUntil(until);
            case "sleep" -> Thread.sleep(1000);
            case "wait" -> {
                synchronized (o) {
                    o.wait(1000);
                }
            }
        }
        System.out.println((System.nanoTime() - from) / 1_000_000);
    }
}
