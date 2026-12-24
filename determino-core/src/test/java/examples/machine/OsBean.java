package examples.machine;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Comparator;
import java.util.stream.Collectors;

/** All that the operating system's bean says, by {@code com.sun.management}'s interfaces: what a health monitor reads. */
public final class OsBean {
    private OsBean() {}

    public static String all() throws Exception {
        var os = (com.sun.management.UnixOperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        StringBuilder out = new StringBuilder();
        for (Method m : Arrays.stream(com.sun.management.UnixOperatingSystemMXBean.class.getMethods())
                .sorted(Comparator.comparing(Method::getName))
                .collect(Collectors.toList())) {
            if (m.getParameterCount() == 0 && !m.getName().equals("getObjectName")) {
                out.append(m.getName()).append('=').append(m.invoke(os)).append('\n');
            }
        }
        return out.toString();
    }

    /** The same beans, asked for by type, one and in a list. */
    public static String byType() {
        long pid = ManagementFactory.getRuntimeMXBean().getPid();
        var os = ManagementFactory.getPlatformMXBean(com.sun.management.OperatingSystemMXBean.class);
        return (ManagementFactory.getPlatformMXBean(java.lang.management.RuntimeMXBean.class).getPid() == pid)
                + " " + os.getCpuLoad()
                + " " + ManagementFactory.getPlatformMXBeans(java.lang.management.OperatingSystemMXBean.class).get(0).getVersion()
                + " " + ManagementFactory.getPlatformMXBean(java.lang.management.ThreadMXBean.class).getThreadCount()
                + " " + ManagementFactory.getPlatformMXBeans(java.lang.management.GarbageCollectorMXBean.class).get(0).getName();
    }
}
