package examples.machine;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;

/** Dumps its threads through the thread bean, as a test harness's detector of stuck tests does. */
public final class ThreadDump {
    private ThreadDump() {}

    public static void main(String[] args) throws InterruptedException {
        ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        Object lock = new Object();
        Thread sleeper = new Thread(ThreadDump::sleeps, "sleeper");
        sleeper.setDaemon(true);
        sleeper.setPriority(7);
        Thread blocked = new Thread(() -> {
            synchronized (lock) {
                System.out.println("in");
            }
        }, "blocked");
        Thread virtual = Thread.ofVirtual().name("virtual").start(ThreadDump::sleeps);
        synchronized (lock) {
            sleeper.start();
            blocked.start();
            Thread.sleep(20);
            say("all", bean.dumpAllThreads(false, false));
            say("ids", bean.getThreadInfo(new long[] {sleeper.threadId(), blocked.threadId()}));
            say("one", bean.getThreadInfo(sleeper.threadId(), 1));
        }
        blocked.join();
        System.out.println("ids " + Arrays.stream(bean.getAllThreadIds()).anyMatch(id -> id == sleeper.threadId())
                + " " + Arrays.stream(bean.getAllThreadIds()).anyMatch(id -> id == virtual.threadId()));
        System.out.println("ended " + bean.getThreadInfo(blocked.threadId()) + " virtual " + bean.getThreadInfo(virtual.threadId()));
        try {
            bean.getThreadInfo(0);
        } catch (IllegalArgumentException e) {
            System.out.println(e.getMessage());
        }
        System.out.println("cpu " + bean.getThreadCpuTime(sleeper.threadId()) / Long.MAX_VALUE);
    }

    private static void sleeps() {
        try {
            Thread.sleep(1_000);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void say(String what, ThreadInfo... infos) {
        for (ThreadInfo i : infos) {
            String name = i.getThreadName();
            if (name.equals("main") || name.equals("sleeper") || name.equals("blocked")) { // A JVM has threads of its own.
                System.out.println(what + " " + name + " " + i.getThreadState() + " daemon " + i.isDaemon() + " priority " + i.getPriority()
                        + (what.equals("all") // The JDK's own frames (inside Thread.sleep) aren't said: determino has none.
                                ? " in " + Arrays.stream(i.getStackTrace())
                                        .filter(f -> f.getClassName().startsWith("examples.") && !f.getClassName().contains("$$Lambda"))
                                        .map(f -> f.getMethodName().startsWith("lambda$") ? "lambda" : f.getMethodName())
                                        .toList()
                                : " frames " + i.getStackTrace().length));
            }
        }
    }
}
