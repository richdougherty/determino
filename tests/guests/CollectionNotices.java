import com.sun.management.GarbageCollectionNotificationInfo;
import com.sun.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryNotificationInfo;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.management.NotificationEmitter;
import javax.management.openmbean.CompositeData;

/** Is told of collections, and of limits that are passed, and prints it. Small collections of a real OpenJ9 are left out. */
class CollectionNotices {
    static final BlockingQueue<String> TOLD = new LinkedBlockingQueue<>();
    static long order = -1;

    public static void main(String[] args) throws Exception {
        for (var bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (bean.getName().contains("scavenge")) continue;
            var collector = (GarbageCollectorMXBean) bean;
            System.out.println(bean.getName() + " " + collector.getLastGcInfo());
            ((NotificationEmitter) bean).addNotificationListener((told, handed) -> {
                var of = GarbageCollectionNotificationInfo.from((CompositeData) told.getUserData());
                var info = of.getGcInfo();
                boolean isInOrder = told.getSequenceNumber() > order;
                order = told.getSequenceNumber();
                TOLD.add(told.getType() + " " + isInOrder + " " + told.getMessage() + ", " + of.getGcName() + ", "
                    + of.getGcAction() + ", " + of.getGcCause() + ", " + info.getId() + ", "
                    + new TreeSet<>(info.getMemoryUsageBeforeGc().keySet())
                    + info.getMemoryUsageBeforeGc().keySet().equals(info.getMemoryUsageAfterGc().keySet())
                    + (info.getDuration() == info.getEndTime() - info.getStartTime())
                    + info.getCompositeType().keySet() + by() + handed);
            }, null, " handed");
        }
        // A real OpenJ9 tells only once its thread has begun.
        Thread.sleep(300);
        for (int i = 0; i < 2; i++) collect("collected");
        for (var bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (bean.getName().contains("scavenge")) continue;
            var last = ((GarbageCollectorMXBean) bean).getLastGcInfo();
            System.out.println(bean.getName() + " " + (last == null ? null : last.getId() + " " + last.values().size()));
        }

        order = Long.MAX_VALUE;
        ((NotificationEmitter) ManagementFactory.getMemoryMXBean()).addNotificationListener((told, handed) -> {
            var info = MemoryNotificationInfo.from((CompositeData) told.getUserData());
            TOLD.add(told.getType() + " " + told.getMessage() + ", " + info.getPoolName() + ", " + info.getCount() + ", "
                + (info.getUsage().getUsed() > 0) + by() + handed);
        }, null, null);
        // Of the pools, those that everything ends up in.
        List<MemoryPoolMXBean> pools = ManagementFactory.getMemoryPoolMXBeans().stream()
            .filter(p -> p.getType() == MemoryType.HEAP && p.isUsageThresholdSupported())
            .filter(p -> !p.getName().matches(".*(LOA|Young|nursery|eden|survivor|reserved).*")).toList();
        for (var p : pools) p.setUsageThreshold(1);
        look("a limit of 1", pools);
        collect("collected");
        look("still", pools);
        for (var p : pools) p.setUsageThreshold(20_000_000);
        look("20 million", pools);
        byte[] big = new byte[30_000_000];
        collect("with an array of 30 million");
        look("then", pools);
        big[0]++;
        big = null;
        collect("without it");
        look("then", pools);
        for (var p : pools) p.setCollectionUsageThreshold(1);
        look("a limit after collections", pools);
        collect("collected");
        look("then", pools);
        collect("again");
        look("then", pools);
        System.exit(0);
    }

    static String by() {
        Thread t = Thread.currentThread();
        return " by " + t.getName() + " " + t.isDaemon() + " " + t.getPriority() + " " + t.getThreadGroup().getName();
    }

    static void collect(String when) throws Exception {
        System.gc();
        print(when);
    }

    static void print(String when) throws Exception {
        System.out.println("-- " + when);
        for (String s; (s = TOLD.poll(300, TimeUnit.MILLISECONDS)) != null; ) System.out.println(s);
    }

    static void look(String when, List<MemoryPoolMXBean> pools) throws Exception {
        print(when);
        for (var p : pools) {
            System.out.println(p.getName() + " " + p.isUsageThresholdExceeded() + " " + p.getUsageThresholdCount() + " "
                + p.isCollectionUsageThresholdExceeded() + " " + p.getCollectionUsageThresholdCount());
        }
    }
}
