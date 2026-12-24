package examples.io;

import java.net.NetworkInterface;
import java.net.URL;
import java.nio.file.Path;
import java.util.Scanner;

/**
 * Guests that reach the host for real through the JDK's own code: the rewriter sees the guest's call (to a JDK API it
 * leaves alone) but not the JDK's calls inside it. For RealIoTest: the host agent's checks in front of the JDK's
 * native methods stop each one before it happens.
 */
public final class Escapes {
    /**
     * URL.equals resolves both hosts to compare them (URLStreamHandler.hostsEqual): a real DNS lookup, from inside
     * java.net, where the sandbox's simulated network never sees it.
     */
    @SuppressWarnings("deprecation")
    public static String urlEquals() throws Exception {
        return Boolean.toString(new URL("http://a.determino-escape.invalid/").equals(new URL("http://b.determino-escape.invalid/")));
    }

    /** Scanner(Path) opens the file itself, through the JDK's own Files: the host's file system, not the sandbox's. */
    public static String scannerOnAPath() throws Exception {
        try (Scanner s = new Scanner(Path.of("/etc/hostname"))) {
            return s.hasNextLine() ? "read the host's /etc/hostname" : "empty";
        }
    }

    /** java.util.logging's FileHandler writes its log file, and a lock file beside it: on the node's disk (once, the host's). */
    public static String fileHandler() throws Exception {
        java.util.logging.FileHandler h = new java.util.logging.FileHandler("%t/determino-escape-%u.log");
        h.close();
        return "wrote " + java.nio.file.Files.exists(java.nio.file.Path.of("/tmp/determino-escape-0.log"));
    }

    /** The host's network interfaces: its real addresses, not the simulated host's. */
    public static String networkInterfaces() throws Exception {
        return Integer.toString(java.util.Collections.list(NetworkInterface.getNetworkInterfaces()).size());
    }

    /**
     * JAAS, as ZooKeeper's server asks it (ServerCnxnFactory.configureSaslLogin): the JDK's ConfigFile would look for
     * login files on the host. The sandbox answers: none, unless the guest set a configuration.
     */
    public static String jaas() {
        var c = javax.security.auth.login.Configuration.getConfiguration();
        String before = String.valueOf(c.getAppConfigurationEntry("Server"));
        javax.security.auth.login.Configuration.setConfiguration(new javax.security.auth.login.Configuration() {
            @Override
            public javax.security.auth.login.AppConfigurationEntry[] getAppConfigurationEntry(String name) {
                return new javax.security.auth.login.AppConfigurationEntry[0];
            }
        });
        return before + " " + javax.security.auth.login.Configuration.getConfiguration().getAppConfigurationEntry("Server").length;
    }

    /** An option of the JVM's, as its diagnostic bean tells it: the host JVM's. (The other platform beans are the run's.) */
    public static String vmOption() {
        return java.lang.management.ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class)
                                .getVMOption("MaxHeapSize")
                        == null
                ? "unknown"
                : "1";
    }

    /** A properties bundle from the class path (Tomcat's StringManager): read from a jar or directory, by the JDK. */
    public static String bundle() {
        return java.util.ResourceBundle.getBundle("examples.io.Messages").getString("greeting");
    }

    /** File.toURI asks whether the path is a directory, for the trailing slash (Tomcat's ConfigurationSource). */
    public static String fileToUri() {
        return new java.io.File("/usr").toURI() + " " + new java.io.File("/nowhere/x").toURI();
    }

    /** ZipFile opens its file itself, inside java.util.zip (a RandomAccessFile of its own): the host's file system. */
    public static String zipFile() throws Exception {
        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile("/etc/hostname")) {
            return "opened the host's /etc/hostname: " + z.size();
        }
    }

    /** The processes the host is running, as ProcessHandle lists them. */
    public static String processes() {
        return Long.toString(ProcessHandle.allProcesses().count() > 0 ? 1 : 0);
    }

    /** Neither: a guest that only uses what the sandbox simulates, and loads classes (real reads, by the JVM). */
    public static String quiet() throws Exception {
        return new StringBuilder("ok").append(java.util.List.of(1, 2).size()).toString();
    }

    /** A thread that runs a JDK's method and nothing of the program's. */
    public static String threadOfTheJdks() throws InterruptedException {
        Thread t = new Thread(ProcessHandle::allProcesses);
        t.start();
        t.join();
        return "joined";
    }

    private static final class Counts {
        static final long PROCESSES = ProcessHandle.allProcesses().count();
    }

    public static String classInitialiser() {
        return "" + (Counts.PROCESSES > 0);
    }

    /** JDK 25's; an older one has no such type. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static String aotCache() {
        Class type;
        try {
            type = Class.forName("jdk.management.HotSpotAOTCacheMXBean");
        } catch (ClassNotFoundException e) {
            return "none";
        }
        Object bean = java.lang.management.ManagementFactory.getPlatformMXBean(type);
        return bean == null && java.lang.management.ManagementFactory.getPlatformMXBeans(type).isEmpty()
                ? "none"
                : "the host's";
    }
}
