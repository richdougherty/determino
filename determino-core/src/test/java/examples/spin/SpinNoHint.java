package examples.spin;

/** {@code examples.MessagePassing} without its spin hint: nothing but the loop's shape says the reader is waiting. */
public class SpinNoHint {
    static int data;
    static boolean ready;

    public static void main(String[] args) throws InterruptedException {
        Thread writer = new Thread(() -> {
            data = 42;
            ready = true;
        });
        writer.start();
        while (!ready) {
        }
        System.out.println(data);
        writer.join();
    }
}
