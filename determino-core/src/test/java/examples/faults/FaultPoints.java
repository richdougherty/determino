package examples.faults;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.Guest;

/** Sandbox.Builder.faultPoint("examples.faults.FaultPoints$Worker#step"): a crash at the third step's entry. */
public class FaultPoints {
    public static final class Worker {
        int done;

        int step() {
            done++;
            return done;
        }
    }

    public static void main(String[] args) throws Exception {
        List<String> seen = new ArrayList<>();
        Worker w = new Worker();
        int[] entries = new int[1];
        Guest.onFaultPoint((point, self) -> {
            seen.add(point + (self == w ? " on w" : ""));
            if (point.endsWith(":entry") && ++entries[0] == 3) {
                Guest.kill("n1"); // this thread is on n1: it stops here, step 3 never runs
            }
        });
        Thread t = new Thread(() -> {
            Guest.setHost("n1");
            for (int i = 0; i < 5; i++) w.step();
        }, "worker");
        t.start();
        t.join();
        System.out.println("done " + w.done);
        System.out.println(String.join("\n", seen));
    }
}
