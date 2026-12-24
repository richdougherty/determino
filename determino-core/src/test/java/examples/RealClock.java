package examples;

/** Used outside the instrumentation boundary, to show code there runs uncontrolled. */
public class RealClock {
    public static long now() {
        return System.currentTimeMillis();
    }
}
