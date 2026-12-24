package examples.files;

import nz.rd.determino.Guest;

/**
 * A thread on n1 holds a monitor another host also uses (in one JVM, shared state is the simulator's own, or a
 * library's statics) when n1 crashes: the monitor must be free afterwards, as a dead process's locks are.
 */
public class CrashHeldLock {
    static final Object SHARED = new Object();
    static volatile boolean holding;

    public static void main(String[] args) throws Exception {
        Thread holder = new Thread(() -> {
            Guest.setHost("n1");
            synchronized (SHARED) {
                holding = true;
                while (true) {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "holder");
        holder.start();
        while (!holding) {
            Thread.sleep(10);
        }
        Guest.setHost("n2");
        Guest.kill("n1");
        synchronized (SHARED) {
            System.out.println("acquired after the crash");
        }
    }
}
