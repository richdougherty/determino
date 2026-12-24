package examples.machine;

import java.lang.management.ManagementFactory;
import java.lang.management.RuntimeMXBean;

/**
 * A runtime bean got on other threads, read on main after a sleep: one thread has ended, the other waits for main.
 * Each read is main's, on the run's clock.
 */
public class BeanOtherThread {
    static volatile RuntimeMXBean bean;

    public static void main(String[] args) throws Exception {
        Thread t = new Thread(() -> bean = ManagementFactory.getRuntimeMXBean());
        t.start();
        t.join();
        Thread.sleep(100);
        System.out.println("uptime=" + bean.getUptime() + " again=" + (bean == ManagementFactory.getRuntimeMXBean()));
        Object lock = new Object();
        boolean[] read = new boolean[1];
        Thread waiter = new Thread(() -> {
            bean = ManagementFactory.getRuntimeMXBean();
            synchronized (lock) {
                while (!read[0]) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                }
            }
        });
        waiter.start();
        Thread.sleep(50);
        System.out.println("uptime=" + bean.getUptime());
        synchronized (lock) {
            read[0] = true;
            lock.notifyAll();
        }
        waiter.join();
    }
}
