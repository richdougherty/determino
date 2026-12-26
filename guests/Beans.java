import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;

/** What a program can find out about its memory: only what holds on any JVM. */
public class Beans {
    static Object kept;

    public static void main(String[] args) {
        Runtime r = Runtime.getRuntime();
        long before = r.totalMemory() - r.freeMemory();
        MemoryUsage first = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        kept = new byte[10 << 20];
        MemoryUsage then = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        long after = r.totalMemory() - r.freeMemory();
        System.out.println(before > 0 && r.freeMemory() > 0 && r.totalMemory() <= r.maxMemory());
        System.out.println(after - before >= 10 << 20);
        System.out.println(then.getUsed() - first.getUsed() >= 10 << 20);
        System.out.println(then.getUsed() <= then.getCommitted());
        System.out.println(ManagementFactory.getMemoryPoolMXBeans() != null);
        System.out.println(ManagementFactory.getGarbageCollectorMXBeans() != null);
    }
}
