package examples.race;

/** Two threads increment a shared counter without synchronisation: updates can be lost. */
public class Counter {
    static int count;

    public static void main(String[] args) throws InterruptedException {
        Runnable work = () -> {
            for (int i = 0; i < 100; i++) {
                count++;
            }
        };
        Thread a = new Thread(work);
        Thread b = new Thread(work);
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println(count);
    }
}
