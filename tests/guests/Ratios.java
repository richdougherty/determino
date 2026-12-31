import com.sun.management.HotSpotDiagnosticMXBean;
import java.lang.management.ManagementFactory;

/** What the JVM says of options that differ between its versions and its collectors. */
public class Ratios {
    public static void main(String[] args) {
        var bean = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
        for (String name : new String[] {
            "MinHeapFreeRatio", "MaxHeapFreeRatio", "FullGCHeapDumpLimit", "ZGCIntensity", "UseCompressedClassPointers", "UseCompactObjectHeaders"
        }) {
            try {
                var o = bean.getVMOption(name);
                System.out.println(name + "=" + o.getValue() + ", " + o.getOrigin() + ", " + (o.isWriteable() ? "can be set" : "fixed"));
            } catch (IllegalArgumentException e) {
                System.out.println(e.getMessage());
            }
        }
    }
}
