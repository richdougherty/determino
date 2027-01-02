import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;

/** The version of the management interface, and whether the JVM's own version is as the JDK's file {@code release} has it. */
public class JvmVersions {
    public static void main(String[] args) throws Exception {
        System.out.println("management " + ManagementFactory.getRuntimeMXBean().getManagementSpecVersion());
        for (String line : Files.readAllLines(Path.of(System.getProperty("java.home"), "release"))) {
            if (line.startsWith("JVM_VERSION=") && line.contains("openj9")) {
                System.out.println("as in its file: " + line.contains('"' + System.getProperty("java.vm.version") + '"'));
            }
        }
    }
}
