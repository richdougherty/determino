package examples;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Publishing through an AtomicBoolean is correct. The JDK isn't instrumented, so this checks that
 * the conservative fences around JDK calls don't report a false bug.
 */
public class AtomicPublish {
    static int data;
    static final AtomicBoolean ready = new AtomicBoolean();

    public static void main(String[] args) throws InterruptedException {
        Thread writer = new Thread(() -> {
            data = 42;
            ready.set(true);
        });
        writer.start();
        while (!ready.get()) {
            Thread.onSpinWait();
        }
        System.out.println(data);
        writer.join();
    }
}
