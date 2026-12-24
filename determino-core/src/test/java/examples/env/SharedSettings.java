package examples.env;

import java.util.Locale;
import java.util.TimeZone;

/** What a process's threads share of the JVM's settings, set by one thread and read by another. */
public class SharedSettings {
    /** One thread sets {@code a} and reads {@code b}, the other the other way round. */
    public static String properties() throws Exception {
        String[] saw = new String[2];
        both(
                () -> {
                    System.setProperty("a", "1");
                    saw[0] = System.getProperty("b");
                },
                () -> {
                    System.setProperty("b", "1");
                    saw[1] = System.getProperty("a");
                });
        return saw[0] + " " + saw[1];
    }

    public static String localeAndZone() throws Exception {
        String[] saw = new String[2];
        both(
                () -> {
                    Locale.setDefault(Locale.FRANCE);
                    saw[0] = TimeZone.getDefault().getID();
                },
                () -> {
                    TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"));
                    saw[1] = Locale.getDefault().toString();
                });
        return saw[0] + " " + saw[1];
    }

    private static void both(Runnable a, Runnable b) throws InterruptedException {
        Thread t = new Thread(a);
        Thread u = new Thread(b);
        t.start();
        u.start();
        t.join();
        u.join();
    }

    /** {@code System.setProperties}: the object itself from then on, its defaults with it; null for the first ones. */
    public static String setProperties() {
        System.setProperty("x", "1");
        System.setProperties(System.getProperties());
        String same = System.getProperty("x");
        java.util.Properties own = new java.util.Properties(System.getProperties());
        System.setProperties(own);
        own.setProperty("y", "2");
        String after = System.getProperty("x") + " " + System.getProperty("y") + " " + (System.getProperties() == own);
        System.setProperties(null);
        return same + ", " + after + ", " + System.getProperty("x") + " " + System.getProperty("os.name");
    }
}
