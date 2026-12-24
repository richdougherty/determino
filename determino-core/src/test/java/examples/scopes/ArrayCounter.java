package examples.scopes;

/** Two threads each add one to the same array element: modelled, an add can be lost. */
public class ArrayCounter {
    public static String run() throws InterruptedException {
        int[] counts = new int[1];
        Thread a = new Thread(() -> counts[0]++);
        Thread b = new Thread(() -> counts[0]++);
        a.start();
        b.start();
        a.join();
        b.join();
        return String.valueOf(counts[0]);
    }
}
