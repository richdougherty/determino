package examples;

/** Guest code holding System.out's monitor, while another thread prints. */
public class PrintStreamLocks {
    public static void main(String[] args) throws InterruptedException {
        Thread a = new Thread(() -> {
            synchronized (System.out) {
                System.out.print("a1 ");
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                System.out.println("a2");
            }
        });
        Thread b = new Thread(() -> System.out.println("b"));
        a.start();
        b.start();
        a.join();
        b.join();
    }
}
