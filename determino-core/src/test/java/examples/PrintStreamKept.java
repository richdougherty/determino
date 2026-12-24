package examples;

import java.io.PrintStream;

/** Threads that print through one {@code System.out}, kept in a field as a logger keeps it. */
public class PrintStreamKept {
    private static final PrintStream OUT = System.out;

    /** Prints a line in the way {@code how} says, from two threads. */
    public static void twoThreads(String how) throws InterruptedException {
        Runnable print = () -> {
            String name = Thread.currentThread().getName();
            switch (how) {
                case "println" -> OUT.println(name);
                case "format" -> OUT.format("%s%n", name);
                case "printf" -> OUT.printf("%s%n", name);
                case "print" -> OUT.print(name);
                default -> throw new IllegalArgumentException(how);
            }
        };
        Thread a = new Thread(print, "a");
        Thread b = new Thread(print, "b");
        a.start();
        b.start();
        a.join();
        b.join();
    }

    /** Whether another thread's {@code System.out} is this one's, whose monitor both then contend for. */
    public static void oneStream() throws InterruptedException {
        PrintStream[] theirs = new PrintStream[1];
        Thread t = new Thread(() -> theirs[0] = System.out);
        t.start();
        t.join();
        System.out.println(theirs[0] == System.out);
    }
}
