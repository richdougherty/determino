/**
 * Threads one after another. Each of the first comes after the one before has been waited for, beside one that nobody waits for. Of
 * the last two the second begins when the first has ended, but nobody has waited for that.
 */
public class Successors {
    static int handedOn, shared, apart;
    static volatile int rounds;

    public static void main(String[] args) throws InterruptedException {
        new Thread(() -> {
            while (rounds < 50) Thread.onSpinWait();
            shared++;
        }).start();
        for (int i = 0; i < 100; i++) {
            Thread t = new Thread(() -> {
                handedOn++;
                shared++;
            });
            t.start();
            t.join();
            rounds = i;
        }
        for (int i = 0; i < 2; i++) {
            new Thread(() -> apart++).start();
            Thread.sleep(1000);
        }
        System.out.println(handedOn);
    }
}
