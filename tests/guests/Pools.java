import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryManagerMXBean;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.util.Arrays;

/** Which parts the memory has, who looks after each, and what a collection changes. */
public class Pools {
    static Object kept;

    public static void main(String[] args) {
        for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
            System.out.println(p.getName() + ": " + p.getType() + " " + Arrays.toString(p.getMemoryManagerNames())
                    + " " + p.isUsageThresholdSupported() + " " + p.isCollectionUsageThresholdSupported()
                    + " " + (p.getCollectionUsage() != null) + " " + p.isValid());
        }
        for (MemoryManagerMXBean m : ManagementFactory.getMemoryManagerMXBeans()) {
            System.out.println(m.getName() + ": " + Arrays.toString(m.getMemoryPoolNames()) + " "
                    + (m instanceof GarbageCollectorMXBean) + " " + m.getObjectName());
        }
        kept = new byte[1 << 20];
        counts();
        System.gc();
        counts();
        ManagementFactory.getMemoryMXBean().gc();
        counts();
        // What was kept is in the part that a collection fills.
        long most = 0;
        for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
            if (p.getCollectionUsage() != null) {
                most = Math.max(most, p.getCollectionUsage().getUsed());
            }
        }
        System.out.println(most >= 1 << 20);
        for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
            if (p.getType() == MemoryType.HEAP && p.isUsageThresholdSupported() && p.getUsage().getUsed() > 1000) {
                System.out.print(p.getName() + " " + p.getUsageThreshold() + " " + p.isUsageThresholdExceeded());
                p.setUsageThreshold(1000);
                p.setCollectionUsageThreshold(1000);
                System.gc();
                System.out.println(" " + p.getUsageThreshold() + " " + p.isUsageThresholdExceeded() + " "
                        + p.isCollectionUsageThresholdExceeded());
            }
        }
        try {
            ManagementFactory.getMemoryPoolMXBeans().get(0).setCollectionUsageThreshold(-1);
        } catch (RuntimeException e) {
            System.out.println(e);
        }
    }

    static void counts() {
        for (GarbageCollectorMXBean g : ManagementFactory.getGarbageCollectorMXBeans()) {
            System.out.print(g.getName() + "=" + g.getCollectionCount() + " " + (g.getCollectionTime() >= 0) + "; ");
        }
        System.out.println();
    }
}
