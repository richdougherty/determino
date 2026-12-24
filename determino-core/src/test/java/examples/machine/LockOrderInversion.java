package examples.machine;
public class LockOrderInversion {
    static final Object a = new Object(), b = new Object(); static int done;
    public static void main(String[] args) throws Exception {
        Thread t = new Thread(() -> { synchronized (b) { Thread.yield(); synchronized (a) { done++; } } });
        t.start(); synchronized (a) { Thread.yield(); synchronized (b) { done++; } }
        t.join(); System.out.println("done=" + done);
    }
}
