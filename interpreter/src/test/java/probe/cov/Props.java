package probe.cov;

/** System properties as a program uses them: one it sets is read back, one it clears is gone, one it changes stays changed. */
public class Props {
    public static Object run() {
        String before = System.getProperty("a.b");
        System.setProperty("a.b", "c");
        String after = System.getProperty("a.b") + " " + System.getProperty("a.b", "dflt") + " " + System.getProperties().getProperty("a.b");
        boolean os = System.getProperties().getProperty("os.name") != null;
        System.clearProperty("a.b");
        String old = System.setProperty("user.language", "xx");
        String bad;
        try {
            bad = System.getProperty("");
        } catch (IllegalArgumentException e) {
            bad = e.getMessage();
        }
        try {
            bad += " / " + System.getProperty(null);
        } catch (NullPointerException e) {
            bad += " / " + e.getMessage();
        }
        return before + " " + after + " " + os + " " + System.getProperty("a.b") + " " + System.getProperty("a.b", "dflt") + " " + (old != null) + " "
            + System.getProperty("user.language") + " " + Integer.getInteger("no.such", 7) + " " + Boolean.getBoolean("no.such") + " " + bad;
    }
}
