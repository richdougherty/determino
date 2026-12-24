package examples.machine;
public class ClockTiming {
    public static void main(String[] a) throws Exception {
        long n0 = System.nanoTime(); long c0 = System.currentTimeMillis(); long i0 = System.currentTimeMillis();
        Thread.sleep(250);
        long n1 = System.nanoTime(); long c1 = System.currentTimeMillis();
        Object o = new Object();
        synchronized (o) { o.wait(100); }
        long n2 = System.nanoTime();
        Thread t = new Thread(() -> { try { Thread.sleep(5000); } catch (Exception e) {} });
        t.start(); t.join(120); long n3 = System.nanoTime(); boolean alive = t.isAlive();
        t.interrupt(); t.join();
        System.out.println("sleep=" + (n1 - n0) / 1_000_000 + "ms wall=" + (c1 - c0) + " wait=" + (n2 - n1) / 1_000_000 + " joinTimeout=" + (n3 - n2) / 1_000_000 + " alive=" + alive + " monotonic=" + (n0 <= n1 && n1 <= n2 && n2 <= n3) + " instants=" + (java.time.Instant.now().toEpochMilli() - i0));
    }
}
