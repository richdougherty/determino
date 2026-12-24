package examples.machine;
public class SleepOrder {
    static StringBuilder order = new StringBuilder();
    public static void main(String[] a) throws Exception {
        java.util.function.IntConsumer r = (int ms) -> { try { Thread.sleep(ms); } catch (InterruptedException e) {} synchronized (order) { order.append(ms).append(','); } };
        Thread t300 = new Thread(() -> r.accept(300)); Thread t100 = new Thread(() -> r.accept(100)); Thread t200 = new Thread(() -> r.accept(200));
        t300.start(); t100.start(); t200.start(); t300.join(); t100.join(); t200.join();
        System.out.println(order + " t=" + (System.nanoTime() / 1_000_000) + "ms");
    }
}
