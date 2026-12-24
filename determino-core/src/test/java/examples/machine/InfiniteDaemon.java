package examples.machine;
public class InfiniteDaemon {
    public static void main(String[] a) throws Exception {
        Thread d = new Thread(() -> { while (true) { Thread.onSpinWait(); } });
        d.setDaemon(true); d.start();
        Thread.sleep(50);
        System.out.println("main done, daemon alive=" + d.isAlive());
    }
}
