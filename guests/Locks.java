import java.util.concurrent.locks.ReentrantLock;

/** Two threads add under the JDK's lock. */
public class Locks {
    static final ReentrantLock lock = new ReentrantLock();
    static int count;

    static void add() {
        lock.lock();
        try {
            count = count + 1;
        } finally {
            lock.unlock();
        }
    }

    public static void main(String[] args) throws Exception {
        Thread a = new Thread(Locks::add), b = new Thread(Locks::add);
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println("count " + count);
    }
}
