package examples;

/** Two threads each add one to a shared counter without synchronisation: one update can be lost. */
public class LostUpdate {
    static int count;

    public static void main(String[] args) throws InterruptedException {
        Runnable add = () -> count++;
        Thread a = new Thread(add);
        Thread b = new Thread(add);
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println(count);
    }
}
