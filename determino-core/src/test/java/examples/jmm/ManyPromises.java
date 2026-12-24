package examples.jmm;

import java.util.concurrent.locks.LockSupport;

/** Reads that a compiler could make later than they stand, of fields that nothing writes meanwhile. */
public final class ManyPromises {
    private ManyPromises() {}

    private static final class Box {
        int full;

        void fill() {
            full = 1;
        }
    }

    private static volatile boolean over;

    /** Another thread looks now and then whether it is over, for as long as it takes. */
    private static Thread poller() {
        Thread t = new Thread(() -> {
            while (!over) {
                LockSupport.parkNanos(1_000);
            }
        });
        t.setDaemon(true);
        t.start();
        return t;
    }

    /** One read each of 300 boxes, all of them empty. */
    public static String many() throws InterruptedException {
        Box[] boxes = new Box[300];
        for (int i = 0; i < boxes.length; i++) {
            boxes[i] = new Box();
        }
        Thread poller = poller();
        int full = 0;
        for (Box b : boxes) {
            full += b.full;
        }
        over = true;
        poller.join();
        boxes[0].fill();
        return "full " + full;
    }

    /** One read, and then a volatile write, which C2 doesn't move the read past. */
    public static String one() throws InterruptedException {
        Box box = new Box();
        Thread poller = poller();
        int full = box.full;
        over = true;
        poller.join();
        box.fill();
        return "full " + full;
    }

    /** One read, and work without end if it saw what no thread writes before {@link Box#fill}. */
    public static String worksOnWhatItRead() throws InterruptedException {
        Box box = new Box();
        Thread other = poller();
        int full = box.full;
        while (full != 0) {
            Thread.sleep(1);
        }
        over = true;
        other.join();
        box.fill();
        return "full " + full;
    }
}
