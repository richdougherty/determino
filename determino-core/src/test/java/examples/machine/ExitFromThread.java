package examples.machine;
public class ExitFromThread {
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { try { Thread.sleep(10); } catch (Exception e) {} System.exit(3); });
        t.start(); t.join(); System.out.println("never");
    }
}
