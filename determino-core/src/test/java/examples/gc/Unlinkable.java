package examples.gc;

/**
 * A class that is loaded and never linked, and couldn't be: its code names classes that aren't there. Netty's logger
 * probe leaves one such behind ({@code Log4JLogger}, without Log4j on the class path), and the run's collector, which
 * reads every class's statics, must not be the one to link it.
 */
public final class Unlinkable {
    private Unlinkable() {}

    /** Loads {@code name} without linking it, then asks for a collection. */
    public static String loadedOnly(String name) throws Exception {
        Class.forName(name, false, Unlinkable.class.getClassLoader());
        System.gc();
        return "collected";
    }
}
