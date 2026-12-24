package examples.env;

import java.util.Map;
import java.util.Properties;

/**
 * The guest's view of its environment: system properties (the sandbox's copy of a JVM's), the
 * environment (what the sandbox was built with), and the line separator (fixed).
 */
public final class SystemState {
    private SystemState() {}

    public static String scenario(String variant) {
        switch (variant) {
            case "PROPERTIES" -> {
                System.out.print("java.version=" + System.getProperty("java.version", "absent"));
            }
            case "WRITE" -> {
                System.setProperty("determino.test", "inside");
                System.out.print("set then read: determino.test=" + System.getProperty("determino.test"));
            }
            case "READ" -> {
                System.out.print("determino.test=" + System.getProperty("determino.test"));
            }
            case "MAP" -> {
                Properties p = System.getProperties();
                p.setProperty("determino.map", "yes");
                System.out.print("through the map: determino.map=" + System.getProperty("determino.map"));
            }
            case "ENV" -> {
                Map<String, String> env = System.getenv();
                System.out.print("env=" + env.size() + " PATH=" + System.getenv("PATH")
                        + " set=" + (System.getenv("DETERMINO_UNSET") == null));
            }
            case "SEPARATOR" -> {
                System.out.print("sep=<" + System.lineSeparator() + ">");
            }
            case "MACHINE" -> {
                System.out.print("home=" + System.getProperty("user.home") + " os=" + System.getProperty("os.name")
                        + " cp=<" + System.getProperty("java.class.path") + "> sep=" + System.getProperty("line.separator").equals(System.lineSeparator()));
            }
            case "BOXES" -> {
                System.setProperty("determino.n", "42");
                System.setProperty("determino.flag", "true");
                System.out.print(Integer.getInteger("determino.n") + " " + Long.getLong("determino.n", 7L) + " "
                        + Boolean.getBoolean("determino.flag") + " " + Integer.getInteger("determino.absent", 3));
            }
            case "RESET" -> {
                System.setProperty("determino.test", "inside");
                System.setProperties(null);
                System.out.print("after reset: determino.test=" + System.getProperty("determino.test")
                        + " java.version " + (System.getProperty("java.version") != null ? "present" : "absent")
                        + " given=" + System.getProperty("given"));
            }
            default -> throw new IllegalArgumentException(variant);
        }
        return null;
    }
}
