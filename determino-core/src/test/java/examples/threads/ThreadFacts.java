package examples.threads;

import java.util.ArrayList;
import java.util.List;

/**
 * What a program can read off its threads that a JVM numbers or names: ids in the order threads are made, main's id
 * 1, toString as JDK 21 writes it, unnamed threads' names from one counter (a builder's too), a virtual thread's empty
 * name and its group, and getAllStackTraces without virtual threads. Labels from a plain JVM ({@link #main}).
 */
public final class ThreadFacts {
    private ThreadFacts() {}

    public static String facts() throws InterruptedException {
        List<String> out = new ArrayList<>();
        Runnable r = () -> { };
        Thread a = new Thread(r);
        Thread b = new Thread(r);
        long ib = b.threadId();
        long ia = a.threadId();
        out.add("order=" + (ia < ib) + " main=" + Thread.currentThread().threadId());
        out.add("toString=" + a.toString().equals("Thread[#" + ia + "," + a.getName() + ",5,main]"));
        out.add("names=" + a.getName() + "," + b.getName() + "," + new Thread(r).getName() + ","
                + Thread.ofPlatform().inheritInheritableThreadLocals(false).unstarted(r).getName());
        Thread v = Thread.ofVirtual().unstarted(r);
        out.add("virtual=[" + v.getName() + "] group=" + v.getThreadGroup().getName() + " daemon=" + v.isDaemon() + " prio=" + v.getPriority());
        out.add("next=" + new Thread(r).getName());
        Object lock = new Object();
        Thread parked = Thread.ofVirtual().start(() -> {
            synchronized (lock) {
                lock.notifyAll();
            }
        });
        parked.join();
        Thread sleeper = Thread.ofVirtual().start(() -> {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                // ends
            }
        });
        while (sleeper.getState() != Thread.State.TIMED_WAITING) {
            Thread.yield();
        }
        out.add("allStackTraces.virtual=" + Thread.getAllStackTraces().containsKey(sleeper));
        sleeper.interrupt();
        sleeper.join();
        return String.join(" ", out);
    }

    public static void main(String[] args) throws Exception {
        System.out.println(facts());
    }
}
