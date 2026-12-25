package examples.litmus;

import java.lang.invoke.VarHandle;

/** Store buffering, with a full fence between each thread's store and load, and another after the load. */
public class TwoFullFences {
    private int x, y;

    /** Prints what the two threads read. {@code fences}: how many of the two fences each has, the first one first. */
    public static void run(int fences) throws InterruptedException {
        TwoFullFences s = new TwoFullFences();
        int[] r = new int[2];
        Thread a = new Thread(() -> {
            s.x = 1;
            if (fences > 0) {
                VarHandle.fullFence();
            }
            r[0] = s.y;
            if (fences > 1) {
                VarHandle.fullFence();
            }
        });
        Thread b = new Thread(() -> {
            s.y = 1;
            if (fences > 0) {
                VarHandle.fullFence();
            }
            r[1] = s.x;
            if (fences > 1) {
                VarHandle.fullFence();
            }
        });
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println(r[0] + " " + r[1]);
    }
}
