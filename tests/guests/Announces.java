/** A writer that publishes an object and then takes a lock, which its processor waits at until all its stores are done. */
public class Announces {
    static class Box { int size; Box() { size = 42; } }
    static Box box;
    static final Object lock = new Object();
    static void write() {
        box = new Box();
        synchronized (lock) { lock.notifyAll(); }
    }
    static void read() throws InterruptedException {
        Thread.sleep(10);   // the writer comes to its lock first
        Box b = box;
        System.out.println(b == null ? "no box" : "box " + b.size);
    }
    public static void main(String[] a) throws Exception {
        Thread w = new Thread(Announces::write, "writer"), r = new Thread(() -> { try { read(); } catch (InterruptedException e) { } }, "reader");
        w.start(); r.start(); w.join(); r.join();
    }
}
