package examples.machine;

import java.lang.management.ClassLoadingMXBean;
import java.lang.management.CompilationMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.OperatingSystemMXBean;
import java.lang.management.RuntimeMXBean;
import java.lang.management.ThreadMXBean;
import java.util.stream.Collectors;

/**
 * The platform's management beans, as a program reads them to log its machine: each should say what the run's
 * machine is, the same in every run. Before, they were the host JVM's: its pid, its up time on its clock, its
 * thread count, its heap.
 */
public class Beans {
    public static void main(String[] args) throws Exception {
        RuntimeMXBean runtime = ManagementFactory.getRuntimeMXBean();
        System.out.println("runtime: " + runtime.getName() + " pid " + runtime.getPid() + " started " + runtime.getStartTime()
                + " up " + runtime.getUptime() + " args " + runtime.getInputArguments() + " props " + runtime.getSystemProperties().get("os.name")
                + " spec " + runtime.getSpecVersion().equals(String.valueOf(Runtime.version().feature()))
                + " cp " + runtime.getClassPath() + " lib " + runtime.getLibraryPath() + " boot " + runtime.isBootClassPathSupported());
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        System.out.println("threads: " + threads.getThreadCount() + " started " + threads.getTotalStartedThreadCount()
                + " peak " + threads.getPeakThreadCount() + " cpu " + threads.isCurrentThreadCpuTimeSupported()
                + " " + threads.getCurrentThreadCpuTime() + " " + threads.getThreadCpuTime(Thread.currentThread().getId())
                + " deadlocked " + threads.findDeadlockedThreads());
        Thread child = new Thread(() -> {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        }, "sleeper");
        child.setDaemon(true);
        child.start();
        System.out.println("with a child: " + threads.getThreadCount() + " daemons " + threads.getDaemonThreadCount()
                + " started " + threads.getTotalStartedThreadCount());
        child.join();
        System.out.println("after: " + threads.getThreadCount() + " peak " + threads.getPeakThreadCount() + " up " + runtime.getUptime());
        MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
        System.out.println("heap: used " + memory.getHeapMemoryUsage().getUsed() + " max " + memory.getHeapMemoryUsage().getMax()
                + " pending " + memory.getObjectPendingFinalizationCount());
        OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        System.out.println("os: " + os.getAvailableProcessors() + " load " + os.getSystemLoadAverage());
        ClassLoadingMXBean classes = ManagementFactory.getClassLoadingMXBean();
        System.out.println("classes: " + (classes.getLoadedClassCount() > 0) + " unloaded " + classes.getUnloadedClassCount());
        CompilationMXBean compilation = ManagementFactory.getCompilationMXBean();
        System.out.println("compilation: " + compilation.getTotalCompilationTime() + " " + compilation.isCompilationTimeMonitoringSupported());
        System.out.println("collectors: " + ManagementFactory.getGarbageCollectorMXBeans().stream()
                .map(b -> b.getName() + ":" + b.getCollectionCount() + "/" + b.getCollectionTime())
                .collect(Collectors.joining(",")));
        System.out.println("again: " + ManagementFactory.getRuntimeMXBean().getName() + " " + ManagementFactory.getRuntimeMXBean().isBootClassPathSupported());
    }
}
