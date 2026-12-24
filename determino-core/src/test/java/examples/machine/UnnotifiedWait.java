package examples.machine;
public class UnnotifiedWait {
    static int wakes;
    public static void main(String[] a) throws Exception {
        Object o = new Object();
        synchronized (o) { try { o.wait(0); } catch (InterruptedException e) {} }
        wakes++;
        System.out.println("woke " + wakes);
    }
}
