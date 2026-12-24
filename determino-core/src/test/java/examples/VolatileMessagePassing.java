package examples;

/** Publish data through a flag. With a volatile flag, seeing the flag guarantees seeing the data. */
public class VolatileMessagePassing {
    static int data;
    static volatile boolean ready;

    public static void main(String[] args) throws InterruptedException {
        Thread writer = new Thread(() -> {
            data = 42;
            ready = true;
        });
        writer.start();
        while (!ready) {
            Thread.onSpinWait();
        }
        System.out.println(data);
        writer.join();
    }
}
