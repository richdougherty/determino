/** Two threads that each store, ask for the time, and load what the other stores. */
public class Between {
    static int x, y;

    public static void main(String[] args) throws Exception {
        System.nanoTime();
        int[] saw = new int[2];
        Thread a = new Thread(() -> {
            x = 1;
            System.nanoTime();
            saw[0] = y;
        });
        Thread b = new Thread(() -> {
            y = 1;
            System.nanoTime();
            saw[1] = x;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println(saw[0] + " " + saw[1]);
    }
}
