import java.util.concurrent.locks.LockSupport;

/** What an interrupt and an unpark leave for a park that comes later. */
public class Permission {
    static String parks() {
        long from = System.nanoTime();
        LockSupport.parkNanos(200_000_000);
        return System.nanoTime() - from >= 100_000_000 ? "waits" : "passes";
    }

    public static void main(String[] args) throws Exception {
        Thread me = Thread.currentThread();
        me.interrupt();
        Thread.interrupted();
        System.out.println("after an interrupt that was cleared: " + parks());
        me.interrupt();
        String first = parks();
        Thread.interrupted();
        System.out.println("interrupted: " + first + ", then " + parks());
        LockSupport.unpark(me);
        me.interrupt();
        first = parks();
        Thread.interrupted();
        System.out.println("unparked and interrupted: " + first + ", then " + parks());
        LockSupport.unpark(me);
        LockSupport.unpark(me);
        System.out.println("unparked twice: " + parks() + ", then " + parks());
        me.interrupt();
        try {
            Thread.sleep(10);
        } catch (InterruptedException e) {
            System.out.println("after a sleep that was interrupted: " + parks());
        }
        me.interrupt();
        synchronized (me) {
            try {
                me.wait(10);
            } catch (InterruptedException e) {
                System.out.println("after a wait that was interrupted: " + parks());
            }
        }
        for (long until : new long[] {0, 1, System.currentTimeMillis() - 1000}) {
            LockSupport.unpark(me);
            LockSupport.parkUntil(until);
            System.out.println("after a parkUntil whose time is over: " + parks());
        }
        Thread t = new Thread(() -> {
            LockSupport.park();
            System.out.println("woken by an interrupt: " + Thread.interrupted() + ", then " + parks());
        });
        t.start();
        while (t.getState() != Thread.State.WAITING) {
            Thread.sleep(1);
        }
        t.interrupt();
        t.join();
    }
}
