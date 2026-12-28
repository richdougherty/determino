/** Which JVM this is, by what programs look at when they want to know. */
public class Whose {
    public static void main(String[] args) {
        for (String p : new String[] {"name", "vendor", "version", "info", "specification.name", "specification.version"}) {
            System.out.println(p + ": " + System.getProperty("java.vm." + p));
        }
        System.out.println(Runtime.version() + " " + System.getProperty("java.runtime.version") + " " + System.getProperty("java.vendor"));
    }
}
