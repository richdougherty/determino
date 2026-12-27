// flags: ; seconds: 150; arguments: sleep 100 | ping -n 100 127.0.0.1
import java.util.concurrent.TimeUnit;

/** Waits for a process that goes on, and is interrupted. */
public class Awaited {
    public static void main(String[] args) throws Exception {
        Process p = new ProcessBuilder(args).start();
        Thread t = new Thread(() -> {
            for (int i = 0; i < 2; i++) {
                try {
                    System.out.println(i == 0 ? p.waitFor() : p.waitFor(1, TimeUnit.HOURS));
                } catch (InterruptedException e) {
                    System.out.println("interrupted " + Thread.currentThread().isInterrupted() + " " + p.isAlive());
                }
            }
        });
        t.start();
        for (int i = 0; i < 2; i++) {
            Thread.sleep(100);
            t.interrupt();
        }
        t.join();
        p.destroy();
        System.out.println(p.waitFor() + " " + p.waitFor(1, TimeUnit.HOURS) + " " + p.isAlive());
    }
}
