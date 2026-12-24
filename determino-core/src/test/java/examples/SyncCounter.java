package examples;

/** Two threads increment a shared counter under a monitor: always 2000. */
public class SyncCounter {
    private static final Object lock = new Object();
    private static int blockCount;
    private static int methodCount;

    private static synchronized void incrementMethodCount() {
        methodCount++;
    }

    public static void main(String[] args) throws InterruptedException {
        Runnable work = () -> {
            for (int i = 0; i < 1000; i++) {
                synchronized (lock) {
                    blockCount++;
                }
                incrementMethodCount();
            }
        };
        Thread a = new Thread(work);
        Thread b = new Thread(work);
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println(blockCount + " " + methodCount);
    }
}
