package examples.jdk;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.security.auth.login.AppConfigurationEntry;
import javax.security.auth.login.Configuration;

/** The JAAS logins that a process has: of the file that its property names, or none. */
public final class Logins {
    private Logins() {}

    private static final String FILE = "java.security.auth.login.config";

    public static String none() {
        return entry();
    }

    public static String ofAFile() throws Exception {
        Path file = Files.createTempFile("logins", ".conf");
        Files.writeString(file, "Server { com.sun.security.auth.module.UnixLoginModule required debug=true; };\n");
        forget();
        try {
            System.setProperty(FILE, file.toString());
            String byPath = entry();
            Configuration.setConfiguration(null);
            System.setProperty(FILE, "=" + file.toUri());
            return byPath + ", by its URL " + entry();
        } finally {
            forget();
            Files.delete(file);
        }
    }

    public static String ofAFileThatIsNotThere() {
        forget();
        try {
            System.setProperty(FILE, "/none/logins.conf");
            return entry();
        } catch (SecurityException e) {
            return e.toString();
        } finally {
            forget();
        }
    }

    private static String entry() {
        AppConfigurationEntry[] found = Configuration.getConfiguration().getAppConfigurationEntry("Server");
        return found == null ? "none" : found.length + " " + found[0].getLoginModuleName() + " " + found[0].getOptions();
    }

    private static void forget() {
        System.clearProperty(FILE);
        Configuration.setConfiguration(null);
    }
}
