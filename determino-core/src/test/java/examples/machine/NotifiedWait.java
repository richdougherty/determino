package examples.machine;
public class NotifiedWait {
    static final Object lock = new Object(); static boolean ready; static int x, r1, misses;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { synchronized (lock) { while (!ready) { try { lock.wait(); } catch (InterruptedException e) {} } } r1 = x; });
        t.start(); x = 1; synchronized (lock) { ready = true; lock.notify(); } t.join();
        System.out.println("r1=" + r1);
    }
}
