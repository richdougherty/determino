/** Starts so many threads one after the other, and joins each. At the end it asks of the first and of all together. */
public class StartsMany {
    static int count;

    public static void main(String[] args) throws Exception {
        Thread first = null;
        long spent = 0;
        for (int i = 0; i < Integer.parseInt(args[0]); i++) {
            Thread t = new Thread(() -> count++);
            first = first == null ? t : first;
            t.start();
            if (i % 2 == 0) {
                t.interrupt();
            }
            t.join();
            if (i % 50 == 0) {
                long now = ProcessHandle.current().info().totalCpuDuration().get().toNanos();
                if (now < spent) {
                    throw new AssertionError(now + " after " + spent);
                }
                spent = now;
            }
        }
        java.util.concurrent.locks.LockSupport.unpark(first);
        first.interrupt();
        first.join();
        System.out.println(count + " " + first.getState() + " " + first.isInterrupted());
        Thread.currentThread().join();
    }
}
