package examples.jmx;

import java.lang.management.ManagementFactory;
import javax.management.MBeanServer;
import javax.management.ObjectName;

/** Registers an MBean under a fixed name: a second run in the same JVM must find the name free again. */
public class RegisterBean {
    public interface CounterMBean {
        int getCount();
    }

    public static class Counter implements CounterMBean {
        @Override
        public int getCount() {
            return 1;
        }
    }

    public static void main(String[] args) throws Exception {
        MBeanServer server = ManagementFactory.getPlatformMBeanServer();
        ObjectName name = new ObjectName("examples:type=Counter");
        System.out.println("registered before: " + server.isRegistered(name));
        server.registerMBean(new Counter(), name);
        System.out.println("count: " + server.getAttribute(name, "Count"));
    }
}
