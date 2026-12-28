import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.concurrent.CountDownLatch;

/** How long threads ran, and how much they made: what holds on any JVM. */
public class Spent {
    static volatile Object kept;
    static volatile long sum;

    public static void main(String[] args) throws Exception {
        ThreadMXBean beans = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        System.out.println(beans.isThreadCpuTimeSupported() + " " + beans.isCurrentThreadCpuTimeSupported() + " "
                + beans.isThreadCpuTimeEnabled() + " " + beans.isThreadAllocatedMemoryEnabled());
        CountDownLatch made = new CountDownLatch(1), end = new CountDownLatch(1);
        Thread other = new Thread(() -> {
            kept = new byte[1 << 20];
            made.countDown();
            try {
                end.await();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        });
        long before = beans.getCurrentThreadAllocatedBytes(), all = beans.getTotalThreadAllocatedBytes();
        other.start();
        made.await();
        long mine = beans.getCurrentThreadAllocatedBytes() - before;
        System.out.println("the other made it: " + (beans.getThreadAllocatedBytes(other.threadId()) >= 1 << 20) + " " + (mine < 1 << 20));
        long[] each = beans.getThreadAllocatedBytes(new long[] {Thread.currentThread().threadId(), other.threadId(), 123456});
        System.out.println("each: " + (each[0] > 0) + " " + (each[1] >= 1 << 20) + " " + each[2]);
        long wall = System.nanoTime(), time = beans.getCurrentThreadCpuTime();
        for (int i = 0; i < 1000; i++) sum += i;
        time = beans.getCurrentThreadCpuTime() - time;
        System.out.println("it ran: " + (time > 0) + ", no longer than went by: " + (time <= System.nanoTime() - wall));
        long[] times = beans.getThreadCpuTime(new long[] {Thread.currentThread().threadId(), 123456});
        System.out.println((times[0] >= time) + " " + times[1] + " " + (beans.getThreadUserTime(other.threadId()) >= 0));
        long waits = beans.getThreadCpuTime(other.threadId());
        Thread.sleep(50);
        System.out.println("who waits runs no longer: " + (beans.getThreadCpuTime(other.threadId()) - waits < 20_000_000));
        end.countDown();
        other.join();
        System.out.println("gone: " + beans.getThreadCpuTime(other.threadId()) + " " + beans.getThreadAllocatedBytes(other.threadId()));
        System.out.println("all: " + (beans.getTotalThreadAllocatedBytes() - all >= 1 << 20));
        System.out.println("the process: " + (((OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getProcessCpuTime() >= time));
        beans.setThreadCpuTimeEnabled(false);
        System.out.println("off: " + beans.getCurrentThreadCpuTime() + " " + beans.isThreadCpuTimeEnabled());
        beans.setThreadCpuTimeEnabled(true);
        System.out.println("on: " + (beans.getCurrentThreadCpuTime() >= time));
        long most = 0;
        for (var pool : ManagementFactory.getMemoryPoolMXBeans()) most += pool.getPeakUsage().getUsed();
        System.out.println("the most that was used: " + (most >= 1 << 20));
        ManagementFactory.getMemoryPoolMXBeans().forEach(java.lang.management.MemoryPoolMXBean::resetPeakUsage);
        beans.setThreadAllocatedMemoryEnabled(false);
        System.out.println("off: " + beans.getCurrentThreadAllocatedBytes());
    }
}
