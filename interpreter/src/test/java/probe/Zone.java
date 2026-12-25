package probe;

/** The run's own time zone, by the JDK's own code: System.getProperties, the zone data under java.home, DataInputStream. */
public class Zone {
    public static Object run() {
        return java.util.TimeZone.getDefault().getID() + " " + System.getProperties().getProperty("user.timezone");
    }
}
