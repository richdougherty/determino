package examples;

import java.util.Collections;
import java.util.List;
import java.util.Vector;
import java.util.concurrent.TimeUnit;

/** Guests that stall outside the sandbox's control, for StallsTest. */
public final class Stalling {
    /**
     * A deadlock through a real monitor the sandbox can't see coming. A guest's own calls to a JDK method that locks
     * take the sandbox's monitor first (JdkMonitors), but JDK code calling one on the guest's behalf doesn't:
     * {@code Collections.addAll} calls {@code Vector.add} itself. "holder" sleeps (gives up the baton) inside
     * {@code removeIf}, holding the Vector's real monitor; main's addAll then blocks on it for real, and holder can't
     * run again.
     */
    public static String realMonitor() throws Exception {
        Vector<String> list = new Vector<>(List.of("a"));
        Thread holder = new Thread(() -> list.removeIf(k -> {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            return false;
        }), "holder");
        holder.start();
        Thread.sleep(10);
        return String.valueOf(Collections.addAll(list, "main"));
    }

    /** Sleeps through TimeUnit, which is not instrumented: its sleep is the run's {@code Thread.sleep} all the same. */
    public static String repeatedRealSleeps() throws Exception {
        for (int i = 0; i < 20; i++) {
            TimeUnit.MILLISECONDS.sleep(300);
        }
        return "slept";
    }

    /** A real sleep inside JDK code (java.beans', which finds Thread.sleep and calls it itself): it would end, but stalls everyone. */
    public static String realSleepInTheJdk() throws Exception {
        new java.beans.Statement(Thread.class, "sleep", new Object[] {5_000L}).execute();
        return "slept";
    }

    /** A guest subclass's super call: not a call the sandbox locks for (JdkMonitors), so the real monitor is held alone. */
    static final class SlowVector extends Vector<String> {
        private static final long serialVersionUID = 1L;

        boolean slowRemove() {
            return super.removeIf(k -> {
                for (int i = 0; i < 20; i++) {
                    Thread.yield();
                }
                return false;
            });
        }
    }

    /** One thread gives up the baton (yields) holding a Vector's real monitor; nobody else needs it, so nothing deadlocks. */
    public static String realMonitorHeldAtASwitch() throws Exception {
        SlowVector v = new SlowVector();
        v.add("a");
        Thread t = new Thread(v::slowRemove, "holder");
        t.start();
        for (int i = 0; i < 20; i++) {
            Thread.yield();
        }
        t.join();
        return "ok";
    }
}
