import java.util.concurrent.locks.LockSupport;

/** Whether parkUntil with a time that is over takes the thread's permit: if so, the park after it takes its time. */
public class Permits {
    public static void main(String[] args) {
        for (long until : new long[] {0, 1, System.currentTimeMillis() - 1000}) {
            LockSupport.unpark(Thread.currentThread());
            LockSupport.parkUntil(until);
            long from = System.nanoTime();
            LockSupport.parkNanos(200_000_000);
            System.out.println(System.nanoTime() - from >= 100_000_000 ? "taken" : "left");
        }
    }
}
