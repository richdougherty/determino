/** Stores very often and allocates nothing, so that no collection of garbage comes, while the main thread waits for its end. */
public class StoresOn {
    static int last;

    public static void main(String[] args) throws Exception {
        Thread t = new Thread(() -> {
            for (int i = 1; i <= 600_000; i++) {
                last = i;
            }
        });
        t.start();
        t.join();
        System.out.println(last);
    }
}
