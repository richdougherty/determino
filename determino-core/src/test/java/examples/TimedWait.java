package examples;

public class TimedWait {
    public static void main(String[] args) throws InterruptedException {
        Object lock = new Object();
        long start = System.nanoTime();
        synchronized (lock) {
            lock.wait(250);
        }
        Thread sleeper = new Thread(() -> {
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        });
        sleeper.start();
        sleeper.join(100);
        System.out.println("waited " + (System.nanoTime() - start) / 1_000_000 + "ms, sleeper alive " + sleeper.isAlive());
        sleeper.join();
        System.out.println("joined at " + (System.nanoTime() - start) / 1_000_000 + "ms");
    }
}
