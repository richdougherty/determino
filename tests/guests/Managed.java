import java.lang.management.ManagementFactory;
import javax.management.Attribute;
import javax.management.ObjectName;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXConnectorServerFactory;
import javax.management.remote.JMXServiceURL;

/** A management bean, read and set over the network. */
public class Managed {
    public interface ShopMBean {
        int getPlates();
        void setPlates(int n);
    }

    public static class Shop implements ShopMBean {
        private volatile int plates = 3;
        @Override public int getPlates() { return plates; }
        @Override public void setPlates(int n) { plates = n; }
    }

    public static void main(String[] args) throws Exception {
        var beans = ManagementFactory.getPlatformMBeanServer();
        var name = new ObjectName("shop:type=Shop");
        beans.registerMBean(new Shop(), name);
        var server = JMXConnectorServerFactory.newJMXConnectorServer(new JMXServiceURL("service:jmx:rmi://"), null, beans);
        server.start();
        try (JMXConnector c = JMXConnectorFactory.connect(server.getAddress())) {
            var there = c.getMBeanServerConnection();
            System.out.println(there.getAttribute(name, "Plates"));
            there.setAttribute(name, new Attribute("Plates", 12));
            System.out.println(there.getAttribute(name, "Plates"));
        }
        server.stop();
        System.out.println("stopped");
    }
}
