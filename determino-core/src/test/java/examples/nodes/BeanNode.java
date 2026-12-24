package examples.nodes;

import java.lang.management.ManagementFactory;
import java.lang.management.RuntimeMXBean;

/**
 * A node that reads its runtime bean, as a service logs its process: what the bean says is the node's own (its pid,
 * its up time), whichever thread of the node first asked for the bean, and whether that thread has ended.
 */
public class BeanNode {
    /** The bean as the first caller got it: a thread of the node's that has ended by the time it is read again. */
    static RuntimeMXBean bean;

    public static void serve() {}

    public static String name() {
        if (bean == null) {
            bean = ManagementFactory.getRuntimeMXBean();
        }
        return bean.getName() + " pid " + bean.getPid() + " same " + (bean == ManagementFactory.getRuntimeMXBean());
    }

    public static String uptime() {
        if (bean == null) {
            bean = ManagementFactory.getRuntimeMXBean();
        }
        return "up " + bean.getUptime() + " ms";
    }
}
