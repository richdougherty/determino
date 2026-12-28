import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/** Waits 10 seconds for a condition that nobody signals. */
public class Awaits {
    public static void main(String[] args) throws Exception {
        ReentrantLock lock = new ReentrantLock();
        Condition condition = lock.newCondition();
        lock.lock();
        long from = System.nanoTime();
        boolean inTime = condition.await(10, TimeUnit.SECONDS);
        long took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - from);
        System.out.println("await(10 s) returned " + inTime + " after " + took + " ms");
    }
}
