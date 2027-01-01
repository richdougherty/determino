import com.sun.management.HotSpotDiagnosticMXBean;
import java.lang.management.ManagementFactory;

/** How much of the heap a collector is to use, which a program can change, and how large G1's regions are. */
public class SoftLimit {
    static final HotSpotDiagnosticMXBean BEAN = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);

    static void shows(String name) {
        var o = BEAN.getVMOption(name);
        System.out.println(name + "=" + o.getValue() + ", " + o.getOrigin() + (o.isWriteable() ? ", can be set" : ""));
    }

    public static void main(String[] args) {
        shows("SoftMaxHeapSize");
        shows("G1HeapRegionSize");
        String most = BEAN.getVMOption("MaxHeapSize").getValue();
        for (String to : new String[] { "1048576", most, "0", "9999999999999", "-1", "many" }) {
            try {
                BEAN.setVMOption("SoftMaxHeapSize", to);
                shows("SoftMaxHeapSize");
            } catch (IllegalArgumentException e) {
                System.out.println(e.getMessage());
            }
        }
    }
}
