import java.util.ArrayList;
import java.util.List;

/**
 * Keeps so many ended threads, has some wait on one monitor and wakes them all, and asks which threads there are. What
 * it prints doesn't depend on how many have ended.
 */
public class WakesMany {
    static final Object door = new Object();
    static boolean open;
    static int through;

    public static void main(String[] args) throws Exception {
        List<Thread> ended = new ArrayList<>();
        for (int i = 0; i < Integer.parseInt(args[0]); i++) {
            Thread t = new Thread(() -> through++);
            t.start();
            t.join();
            ended.add(t);
        }
        through = 0;
        List<Thread> waiting = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Runnable waits = () -> {
                synchronized (door) {
                    while (!open) {
                        try {
                            door.wait();
                        } catch (InterruptedException e) {
                            throw new AssertionError(e);
                        }
                    }
                    System.out.println(Thread.currentThread().getName() + " is through as number " + through++);
                }
            };
            Thread t = i % 2 == 0 ? Thread.ofPlatform().name("waiter-" + i).unstarted(waits)
                    : Thread.ofVirtual().name("waiter-" + i).unstarted(waits);
            t.start();
            waiting.add(t);
        }
        for (Thread t : waiting) {
            while (t.getState() != Thread.State.WAITING) {
                Thread.onSpinWait();
            }
        }
        Thread[] all = new Thread[20];
        int count = Thread.currentThread().getThreadGroup().enumerate(all);
        for (int i = 0; i < count; i++) {
            System.out.println(all[i].getName() + " " + all[i].getState());
        }
        synchronized (door) {
            open = true;
            door.notifyAll();
        }
        for (Thread t : waiting) {
            t.join();
        }
        System.out.println(Thread.getAllStackTraces().size() + " are left, and " + ended.get(0).getState());
    }
}
