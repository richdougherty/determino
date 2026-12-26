import java.io.Serializable;

/** Two threads come to one invokedynamic at once: both are given the one object that it is linked to. */
public class Once {
    static Object a, b;

    static Object made() {
        return (Runnable & Serializable) () -> { };
    }

    public static void main(String[] args) throws InterruptedException {
        Thread s = new Thread(() -> a = made());
        Thread t = new Thread(() -> b = made());
        s.start();
        t.start();
        s.join();
        t.join();
        System.out.println(a == b);
    }
}
