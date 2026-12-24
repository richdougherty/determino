package examples.timing;

import java.util.concurrent.locks.LockSupport;

/**
 * One thread waits a nanosecond in {@code parkNanos(1)} before it sets a flag; the main thread
 * spins for the flag. With {@code yield} (args[0] "yield"), {@code onSpinWait} ("hint") or nothing
 * at all ("busy") in the loop; or ("work") a loop that reads its own count, and so is never where it was. On a real JVM the nanosecond passes while main spins; in the sandbox
 * it does because spinning takes virtual time ({@code Sandbox.Builder.spinsTakeTime}).
 */
public final class YieldForTimedWait {
    static volatile boolean done;

    public static void main(String[] args) throws Exception {
        String how = args.length > 0 ? args[0] : "yield";
        long wait = args.length > 1 ? Long.parseLong(args[1]) : 1;
        Thread t = new Thread(() -> {
            LockSupport.parkNanos(wait);
            done = true;
        }, "parker");
        t.start();
        long spins = 0;
        if (how.equals("work")) {
            while (!done) {
                if (++spins == Long.MIN_VALUE) {
                    System.out.println("wrapped");
                }
            }
        }
        while (!done) {
            spins++;
            switch (how) {
                case "yield" -> Thread.yield();
                case "hint" -> Thread.onSpinWait();
                default -> { }
            }
        }
        t.join();
        System.out.println("done");
    }
}
