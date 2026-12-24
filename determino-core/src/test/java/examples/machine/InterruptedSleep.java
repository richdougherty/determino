package examples.machine;
public class InterruptedSleep {
    static String report = "";
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> {
            long t0 = System.nanoTime();
            try { Thread.sleep(10_000); report = "slept"; } catch (InterruptedException e) { report = "interrupted after " + (System.nanoTime() - t0) / 1_000_000 + "ms status=" + Thread.currentThread().isInterrupted(); }
        });
        t.start(); Thread.sleep(100); t.interrupt(); t.join();
        Thread u = new Thread(() -> { Thread.currentThread().interrupt(); long t0 = System.nanoTime(); try { Thread.sleep(10_000); report += " | second slept"; } catch (InterruptedException e) { report += " | second: " + (System.nanoTime() - t0) / 1_000_000 + "ms"; } });
        u.start(); u.join();
        System.out.println(report);
    }
}
