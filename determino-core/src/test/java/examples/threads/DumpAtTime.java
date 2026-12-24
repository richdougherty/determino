package examples.threads;

import nz.rd.determino.Guest;

/** A thread waits for a monitor another holds; main records every thread's state at 50 ms of virtual time. */
public class DumpAtTime {
    static final Object LOCK = new Object();

    static void hold() throws InterruptedException {
        synchronized (LOCK) {
            Thread.sleep(100);
        }
    }

    static void waitForIt() {
        synchronized (LOCK) {
            System.out.println("got it");
        }
    }

    public static void main(String[] args) throws Exception {
        Thread holder = new Thread(() -> {
            try {
                hold();
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        }, "holder");
        holder.start();
        Thread.sleep(5);
        Thread waiter = new Thread(DumpAtTime::waitForIt, "waiter");
        waiter.start();
        Thread.sleep(45);
        Guest.noteThreads("at 50 ms");
        holder.join();
        waiter.join();
    }
}
