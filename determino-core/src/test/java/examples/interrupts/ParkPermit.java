package examples.interrupts;

import java.util.concurrent.locks.LockSupport;

/**
 * An interrupt also unparks a thread, so one that isn't parked keeps a permit: its next park returns at once, though the
 * status has been cleared. As JDK 21 does, for platform and virtual threads; each says whether the park took its second.
 */
public final class ParkPermit {
    private ParkPermit() {}

    private static boolean waited() {
        long before = System.nanoTime();
        LockSupport.parkNanos(1_000_000_000L);
        return System.nanoTime() - before >= 900_000_000L; // Windows counts in ticks, and may end a wait a little early.
    }

    /** "false true": one permit, which the first park takes. */
    public static String afterClearing() {
        Thread.currentThread().interrupt();
        Thread.interrupted();
        return waited() + " " + waited();
    }

    /** "true": the park that the interrupt ended took the permit with it. */
    public static String afterAParkItEnded() {
        Thread.currentThread().interrupt();
        LockSupport.park();
        Thread.interrupted();
        return "" + waited();
    }

    /** "false": the exception cleared the status, and the permit is still there. */
    public static String afterASleepItEnded() throws InterruptedException {
        Thread main = Thread.currentThread();
        Thread other = new Thread(main::interrupt);
        other.start();
        try {
            Thread.sleep(60_000);
            return "slept";
        } catch (InterruptedException e) {
            return "" + waited();
        }
    }

    /** "true": a thread that hasn't started has no permit to be given, only the status. */
    public static String beforeItStarted() throws InterruptedException {
        String[] seen = new String[1];
        Thread t = new Thread(() -> {
            Thread.interrupted();
            seen[0] = "" + waited();
        });
        t.interrupt();
        t.start();
        t.join();
        return seen[0];
    }

    /** {@link #afterClearing} on a virtual thread. */
    public static String onAVirtualThread() throws InterruptedException {
        String[] seen = new String[1];
        Thread.ofVirtual().start(() -> seen[0] = afterClearing()).join();
        return seen[0];
    }
}
