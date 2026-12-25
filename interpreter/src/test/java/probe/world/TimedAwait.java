package probe.world;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import nz.rd.determino.guest.Search;

/** A second is plenty for a thread that only counts a latch down; on a slow machine (a world with "timeouts") it can still run out. */
public class TimedAwait {
    public static Object run() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        Thread worker = new Thread(done::countDown);
        Search.from();
        worker.start();
        boolean inTime = done.await(1, TimeUnit.SECONDS);
        Search.until();
        worker.join();
        return inTime ? "in time" : "timed out";
    }
}
