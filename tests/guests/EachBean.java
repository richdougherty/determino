import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.Arrays;
import java.util.TreeSet;
import javax.management.MBeanAttributeInfo;
import javax.management.MBeanServer;
import javax.management.ObjectName;

/// Reads everything that the platform's management beans have, as a monitoring agent does, and says what gives an error.
public class EachBean {
    public static void main(String[] args) throws Exception {
        MBeanServer all = ManagementFactory.getPlatformMBeanServer();
        for (ObjectName bean : new TreeSet<>(all.queryNames(null, null))) {
            for (MBeanAttributeInfo a : all.getMBeanInfo(bean).getAttributes()) {
                try {
                    all.getAttribute(bean, a.getName());
                } catch (Throwable e) {
                    Throwable cause = e;
                    while (cause.getCause() != null) {
                        cause = cause.getCause();
                    }
                    // A pool without a limit says so.
                    if (!a.getName().contains("Threshold")) {
                        System.out.println(bean.getKeyProperty("type") + "." + a.getName() + ": " + cause);
                    }
                }
            }
        }
        try {
            // OpenJ9 tells the kernel's number of a thread: main's, and that of no thread.
            var find = Class.forName("com.ibm.lang.management.ThreadMXBean").getMethod("getNativeThreadId", long.class);
            for (long id : new long[] {Thread.currentThread().getId(), 9999}) {
                try {
                    System.out.println((long) find.invoke(ManagementFactory.getThreadMXBean(), id) > 0);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    System.out.println(e.getCause());
                }
            }
        } catch (ClassNotFoundException e) {
            System.out.println(e.getMessage());
        }
        ManagementFactory.getMemoryMXBean().setVerbose(false);
        ManagementFactory.getClassLoadingMXBean().setVerbose(false);
        System.out.println(ManagementFactory.getMemoryMXBean().isVerbose());
        System.out.println(ManagementFactory.getClassLoadingMXBean().isVerbose());
        System.out.println(ManagementFactory.getCompilationMXBean().getName());
        System.out.println(ManagementFactory.getCompilationMXBean().isCompilationTimeMonitoringSupported());
        System.out.println(ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage().getMax());
        var system = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        System.out.println(system.getCommittedVirtualMemorySize() > 0);
        for (String name : args.length > 0 ? args : new String[] {
            "awt.toolkit", "com.ibm.jcl.checkClassPath", "java.awt.graphicsenv", "java.awt.printerjob",
            "jdk.extensions.name", "sun.management.compiler"}) {
            System.out.println(name + "=" + System.getProperty(name));
        }
    }
}
