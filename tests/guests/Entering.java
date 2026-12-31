import java.lang.management.ManagementFactory;
import java.lang.management.MonitorInfo;
import java.lang.management.ThreadInfo;
import java.util.Arrays;

/** Which monitors a JVM lists for a thread that waits to enter a block or a synchronized method; and which packages there are. */
public class Entering {
    static final Object A = new Object();
    static final Object B = new Object();

    synchronized void inst() {
    }

    static synchronized void stat() {
    }

    static void block() {
        synchronized (A) {
            A.notify();
        }
    }

    static void nested() {
        synchronized (B) {
            synchronized (B) {
                block();
            }
        }
    }

    synchronized void instThenBlock() {
        block();
    }

    static void waits() {
        synchronized (A) {
            try {
                A.wait();
            } catch (InterruptedException e) {
            }
        }
    }

    static void show(String name, Thread t) {
        ThreadInfo i = ManagementFactory.getThreadMXBean().getThreadInfo(new long[] {t.threadId()}, true, true)[0];
        StringBuilder b = new StringBuilder(name + " " + i.getThreadState() + " by " + i.getLockOwnerName() + ":");
        for (MonitorInfo m : i.getLockedMonitors()) {
            b.append(" " + m.getClassName() + "/" + m.getLockedStackDepth() + "/" + m.getLockedStackFrame().getMethodName());
        }
        System.out.println(b);
    }

    static Thread begin(Runnable r, Thread.State s) throws InterruptedException {
        Thread t = new Thread(r);
        t.start();
        while (t.getState() != s) Thread.sleep(1);
        return t;
    }

    public static void main(String[] args) throws InterruptedException {
        Entering m = new Entering();
        Thread waiter = begin(Entering::waits, Thread.State.WAITING);
        show("waits", waiter);
        synchronized (m) {
            synchronized (Entering.class) {
                synchronized (A) {
                    A.notifyAll();
                    while (waiter.getState() != Thread.State.BLOCKED) Thread.sleep(1);
                    show("told", waiter);
                    show("block", begin(Entering::block, Thread.State.BLOCKED));
                    show("nested", begin(Entering::nested, Thread.State.BLOCKED));
                    show("inst", begin(m::inst, Thread.State.BLOCKED));
                    show("stat", begin(Entering::stat, Thread.State.BLOCKED));
                    show("instThenBlock", begin(() -> new Entering().instThenBlock(), Thread.State.BLOCKED));
                }
            }
        }
        System.out.println(Arrays.stream(Package.getPackages()).anyMatch(p -> p.getName().equals("java.lang")));
    }
}
