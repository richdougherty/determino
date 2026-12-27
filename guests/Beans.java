import com.sun.management.HotSpotDiagnosticMXBean;
import com.sun.management.UnixOperatingSystemMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;

/** What a program can find out about its memory and its JVM's options: only what holds on any JVM. */
public class Beans {
    static Object kept;

    public static void main(String[] args) throws Exception {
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
        System.out.println(ManagementFactory.getGarbageCollectorMXBeans() != null);
        long heap = 0;
        boolean another = false;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP) heap += pool.getUsage().getUsed();
            else another |= pool.getName().equals("Metaspace") && pool.getMemoryManagerNames() != null;
        }
        System.out.println(heap >= 10 << 20);
        System.out.println(another);
        boolean wide = System.getProperty("sun.arch.data.model").equals("64");
        System.out.println((option("ObjectAlignmentInBytes") + option("UseCompressedOops")).equals(wide ? "8true" : "nonenone"));
        System.out.println(Long.parseLong(option("MaxHeapSize")) == r.maxMemory());
        System.out.println(option("NoSuchOption").equals("none"));
        UnixOperatingSystemMXBean system = (UnixOperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        long open = system.getOpenFileDescriptorCount();
        try (java.io.FileInputStream in = new java.io.FileInputStream("/etc/resolv.conf")) {
            System.out.println(system.getOpenFileDescriptorCount() == open + 1 && system.getMaxFileDescriptorCount() > open);
        }
        System.out.println(system.getSystemLoadAverage() >= -1 && system.getProcessCpuTime() >= -1);
        System.out.println(system.getProcessCpuLoad() <= 1 && system.getCpuLoad() <= 1);
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        System.out.println(threads.getCurrentThreadCpuTime() >= -1 && threads.getCurrentThreadAllocatedBytes() >= -1);
        System.out.println(!ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class).getDiagnosticOptions().contains(null));
    }

    static String option(String name) {
        try {
            return ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class).getVMOption(name).getValue();
        } catch (IllegalArgumentException e) {
            return "none";
        }
    }
}
