import java.util.concurrent.locks.LockSupport;

/** One unpark, at any time, is enough for one park of a virtual thread. */
public class Unparked {
    public static void main(String[] args) throws InterruptedException {
        System.setProperty("jdk.virtualThreadScheduler.parallelism", "1");
        Thread parks = Thread.ofVirtual().unstarted(() -> {
            LockSupport.park();
            System.out.println("goes on");
        });
        parks.start();
        LockSupport.unpark(parks);
        parks.join();
    }
}
