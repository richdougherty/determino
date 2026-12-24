package examples.threads;

import nz.rd.determino.CarrierThreadLocalsTest;

/** Prints what a thread-local of a class outside the sandbox holds on the main thread and on a thread, then sets both. */
public class LeavesAThreadLocal {
    public static void main(String[] args) throws InterruptedException {
        ThreadLocal<String> outside = CarrierThreadLocalsTest.OUTSIDE;
        System.out.println("main " + outside.get());
        outside.set("left by main");
        Thread t = new Thread(() -> {
            System.out.println("thread " + outside.get());
            outside.set("left by a thread");
        });
        t.start();
        t.join();
    }
}
