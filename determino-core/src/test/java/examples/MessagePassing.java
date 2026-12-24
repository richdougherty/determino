package examples;

/** Publish data through a flag. Without volatile on the flag, the reader may see the flag but stale data. */
public class MessagePassing {
    static int data;
    static boolean ready;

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
