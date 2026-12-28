import java.util.concurrent.locks.LockSupport;

/** Whoever calls locked() waits for a thread that keeps the lock: until main lets it go, or for ever. */
public class Stuck {
    static volatile boolean isThere, goes, never;

    static synchronized String locked() {
        return "locked";
    }

    static void rests() {
        System.out.println("rests");
    }

    public static void main(String[] args) throws Exception {
        Thread holder = new Thread(() -> {
            synchronized (Stuck.class) {
                isThere = true;
                while (!goes) {
                    LockSupport.parkNanos(never ? Long.MAX_VALUE : 1000);
                }
            }
        }, "holder");
        holder.setDaemon(true);
        holder.start();
        while (!isThere) {
            Thread.yield();
        }
        rests();
    }
}
