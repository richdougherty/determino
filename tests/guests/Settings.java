import com.sun.management.HotSpotDiagnosticMXBean;
import com.sun.management.VMOption;
import java.lang.management.ManagementFactory;

/** Options of the JVM that a program reads, and those that it can set. */
public class Settings {
    static final HotSpotDiagnosticMXBean BEAN = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
    static String none;

    static void says(String name) {
        try {
            VMOption o = BEAN.getVMOption(name);
            System.out.println(name + "=" + o.getValue() + " " + o.getOrigin() + " " + o.isWriteable());
        } catch (IllegalArgumentException e) {
            System.out.println(e.getMessage());
        }
    }

    static void sets(String name, String to) {
        try {
            BEAN.setVMOption(name, to);
        } catch (IllegalArgumentException e) {
            System.out.println(e.getMessage());
        }
        says(name);
    }

    static void fails() {
        try {
            none.length();
        } catch (NullPointerException e) {
            System.out.println(e.getMessage());
        }
    }

    public static void main(String[] args) {
        String[] all = {"HeapDumpOnOutOfMemoryError", "HeapDumpPath", "MinHeapFreeRatio", "G1PeriodicGCSystemLoadThreshold",
                "OnOutOfMemoryError", "NativeMemoryTracking", "MaxMetaspaceSize", "TieredCompilation", "EnableNothing"};
        for (String name : all) says(name);
        fails();
        sets("HeapDumpOnOutOfMemoryError", "true");
        sets("HeapDumpPath", "/tmp/" + "dump".repeat(2));
        System.gc();
        says("HeapDumpPath");
        sets("MinHeapFreeRatio", "30");
        sets("MinHeapFreeRatio", "many");
        sets("G1PeriodicGCSystemLoadThreshold", "1.5");
        sets("TieredCompilation", "false");
        sets("EnableNothing", "1");
        sets("ShowCodeDetailsInExceptionMessages", "false");
        fails();
        System.out.println(BEAN.getDiagnosticOptions().stream().filter(o -> o.getOrigin() == VMOption.Origin.MANAGEMENT)
                .map(VMOption::getName).sorted().toList());
    }
}
