import java.time.ZoneId;
import java.util.*;

/** The time zone that a JVM takes from the variable TZ of its process, for each of these. One of them has its summer time in January. */
public class Zones {
    static final String[] ALL = {
        "Europe/Paris", ":America/New_York", "Nowhere/Land", "GMT+2", "UTC+3", "MEZ-1MESZ,M3.5.0,M10.5.0/3", "ABC-5:45", "<-0330>3:30",
        "NZST-12NZDT,M9.5.0,M4.1.0/3", "ABC-"
    };

    @SuppressWarnings("deprecation")
    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            TimeZone zone = TimeZone.getDefault();
            String id;
            try {
                id = ZoneId.systemDefault().getId();
            } catch (RuntimeException e) {
                id = e.toString();
            }
            System.out.println(zone.getID() + ", " + zone.getRawOffset() / 1000 + ", " + zone.useDaylightTime() + ", " + id);
            return;
        }
        String java = ProcessHandle.current().info().command().get();
        for (String tz : ALL) {
            var builder = new ProcessBuilder(java, "-Xshare:auto", "-cp", System.getProperty("java.class.path"), "Zones", "one");
            builder.environment().put("TZ", tz);
            Process p = builder.redirectErrorStream(true).start();
            System.out.print("'" + tz + "': " + new String(p.getInputStream().readAllBytes()));
        }
    }
}
