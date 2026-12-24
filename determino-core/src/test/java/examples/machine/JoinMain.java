package examples.machine;

/** A child joins the run's first thread while it runs: as on a JVM, it waits (for its timeout here). */
public class JoinMain {
    public static void main(String[] args) throws Exception {
        Thread main = Thread.currentThread();
        long[] waited = {0};
        Thread child = new Thread(() -> {
            long t0 = System.nanoTime();
            try {
                main.join(1000);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            waited[0] = System.currentTimeMillis();
        });
        child.start();
        Thread.sleep(200);
        System.out.println("main alive=" + main.isAlive() + " waited=" + waited[0]);
        child.join();
    }
}
