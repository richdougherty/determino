import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import com.sun.management.HotSpotDiagnosticMXBean;

/** How much memory there can be, by all who tell it, and what comes when there is no more. */
public class Heaps {
    public static void main(String[] args) {
        long most = Runtime.getRuntime().maxMemory();
        System.out.println(most);
        System.out.println(ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getMax() == most);
        var options = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
        System.out.println(options.getVMOption("MaxHeapSize").getValue() + " " + options.getVMOption("MaxDirectMemorySize").getValue());
        try {
            System.out.println(ByteBuffer.allocateDirect((int) most / 32 + 1));
        } catch (OutOfMemoryError e) {
            System.out.println(e.getMessage().replaceAll("allocated: \\d+", "allocated"));
        }
        // More than there is in all, but no more at a time: what is let go of is collected.
        byte[] last = null;
        for (long n = 0; n < 2 * most; n += 1 << 20) {
            last = new byte[1 << 20];
        }
        System.out.println(last.length);
        try {
            byte[][] all = new byte[1 << 10][];
            for (int i = 0; i < all.length; i++) {
                all[i] = new byte[1 << 20];
            }
            System.out.println("all of it");
        } catch (OutOfMemoryError e) {
            System.out.println(e.getMessage());
        }
    }
}
