package examples;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Timer;
import java.util.TimerTask;

/** java.util.Timer inside the sandbox: tasks fire on virtual time; a task racing cancel. */
public class Timers {
    /** A one-shot task and a fixed-rate task, observed for one virtual second. */
    public static String schedule() throws InterruptedException {
        long t0 = System.currentTimeMillis();
        Timer timer = new Timer(true); // default name, from a counter: deterministic in a sandbox
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        timer.schedule(new TimerTask() {
            @Override
            public void run() {
                seen.add(Thread.currentThread().getName() + " once@" + (System.currentTimeMillis() - t0));
            }
        }, 500);
        TimerTask repeat = new TimerTask() {
            int n;

            @Override
            public void run() {
                seen.add("rep" + n++ + "@" + (System.currentTimeMillis() - t0));
            }
        };
        timer.scheduleAtFixedRate(repeat, 100, 300);
        Thread.sleep(1000);
        repeat.cancel();
        timer.cancel();
        return String.valueOf(seen);
    }

    /** cancel() racing a task due now: whether it ran depends on the schedule, and is consistent with cancel()'s result. */
    public static String cancelRace() throws InterruptedException {
        Timer timer = new Timer("t", true);
        int[] ran = {0};
        TimerTask task = new TimerTask() {
            @Override
            public void run() {
                synchronized (ran) {
                    ran[0]++;
                }
            }
        };
        timer.schedule(task, 0);
        boolean cancelled = task.cancel();
        Thread.sleep(10);
        timer.cancel();
        synchronized (ran) {
            return "cancelled=" + cancelled + " ran=" + ran[0];
        }
    }
}
