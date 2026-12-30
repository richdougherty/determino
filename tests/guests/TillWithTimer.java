/** Two threads sell, and a third ticks each second for ever, as a server's timer does. */
public class TillWithTimer {
    static volatile int left = 10;
    static volatile long ticks;

    public static void main(String[] args) {
        new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    return;
                }
                ticks++;
            }
        }, "timer").start();
        new Thread(() -> left--, "ann").start();
        new Thread(() -> left--, "bob").start();
    }
}
