package examples.machine;

import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryManagerMXBean;
import java.lang.management.MemoryPoolMXBean;
import java.nio.ByteBuffer;
import javax.management.NotificationEmitter;

/** What a metrics library reads of a JVM's memory: its pools, collectors, buffers and classes, and it listens for collections. */
public final class MemoryBeans {
    private MemoryBeans() {}

    public static String all() {
        ByteBuffer direct = ByteBuffer.allocateDirect(1 << 16);
        StringBuilder out = new StringBuilder();
        for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
            out.append(p.getObjectName() + " " + p.getType() + " " + p.getUsage() + " " + p.isUsageThresholdSupported() + "\n");
        }
        for (MemoryManagerMXBean m : ManagementFactory.getMemoryManagerMXBeans()) {
            out.append(m.getObjectName() + " of " + String.join(",", m.getMemoryPoolNames()) + "\n");
        }
        for (var gc : ManagementFactory.getPlatformMXBeans(com.sun.management.GarbageCollectorMXBean.class)) {
            ((NotificationEmitter) gc).addNotificationListener((n, o) -> out.append("told ").append(n), null, null);
            out.append(gc.getName() + " " + gc.getCollectionCount() + " " + gc.getLastGcInfo() + "\n");
        }
        for (BufferPoolMXBean b : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) {
            out.append(b.getName() + " " + b.getCount() + " " + b.getMemoryUsed() + "\n");
        }
        var classes = ManagementFactory.getClassLoadingMXBean();
        return out.append(classes.getTotalLoadedClassCount() == classes.getLoadedClassCount()).toString()
                + (direct.capacity() > 0 ? "" : direct);
    }
}
