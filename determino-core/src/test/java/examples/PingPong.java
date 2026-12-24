package examples;

/** Two threads take turns using wait/notify. */
public class PingPong {
    private static final Object lock = new Object();
    private static boolean pingsTurn = true;

    public static void main(String[] args) throws InterruptedException {
        Thread ping = new Thread(() -> play(true, "ping"));
        Thread pong = new Thread(() -> play(false, "pong"));
        ping.start();
        pong.start();
        ping.join();
        pong.join();
    }

    private static void play(boolean isPing, String word) {
        for (int i = 0; i < 3; i++) {
            synchronized (lock) {
                while (pingsTurn != isPing) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                }
                System.out.println(word);
                pingsTurn = !isPing;
                lock.notifyAll();
            }
        }
    }
}
