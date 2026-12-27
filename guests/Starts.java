import java.util.concurrent.locks.LockSupport;

/** Threads that the system may refuse: a platform thread, twice, and then virtual ones, which need one to run on. */
public class Starts {
    static volatile int ran;

    static void begin(String name, Thread t) {
        try {
            t.start();
            System.out.println(name + " start returned");
        } catch (Throwable e) {
            System.out.println(name + " " + e + ", is " + t.getState() + ", alive " + t.isAlive());
        }
    }

    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> System.out.println("it runs"));
        begin("platform", t);
        if (t.getState() == Thread.State.NEW) {
            begin("again", t);
        }
        t.join();
        for (int i = 1; i <= 4; i++) {
            begin("virtual " + i, Thread.ofVirtual().unstarted(() -> ran++));
        }
        LockSupport.parkNanos(1_000_000_000L);
        System.out.println(ran + " ran");
        Thread other = new Thread(() -> begin("from another", Thread.ofVirtual().unstarted(() -> ran++)));
        other.start();
        other.join();
        LockSupport.parkNanos(1_000_000_000L);
        System.out.println(ran + " ran");
    }
}
