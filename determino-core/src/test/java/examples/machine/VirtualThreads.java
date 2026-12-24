package examples.machine;
public class VirtualThreads {
    static int n;
    public static void main(String[] a) throws Exception {
        Thread[] ts = new Thread[20];
        for (int i = 0; i < 20; i++) { final int k = i; ts[i] = Thread.ofVirtual().start(() -> { try { Thread.sleep(20 - k); } catch (Exception e) {} synchronized (VirtualThreads.class) { n++; } }); }
        for (Thread t : ts) t.join();
        System.out.println("virtual done=" + n + " isVirtual=" + ts[0].isVirtual());
    }
}
