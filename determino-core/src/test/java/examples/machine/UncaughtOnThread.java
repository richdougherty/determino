package examples.machine;
public class UncaughtOnThread {
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { throw new IllegalStateException("boom from a thread"); });
        t.start(); t.join();
        System.out.println("main survived");
    }
}
