package examples.env;

import java.io.BufferedWriter;
import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.Charset;
import java.nio.file.Paths;
import java.util.ListResourceBundle;
import java.util.Locale;
import java.util.ResourceBundle;

/**
 * What the JDK's code outside a run keeps or reads for the whole JVM, where a program can see it: the system
 * properties its code caches at startup ({@code StaticProperty}), the resource bundle cache's clock, the
 * {@code System.Logger} finder.
 */
public final class HostCaches {
    private HostCaches() {}

    /** What the run's properties say, through the JDK's own code. */
    public static String properties() throws Exception {
        StringWriter s = new StringWriter();
        new PrintWriter(s, true).println();
        StringWriter b = new StringWriter();
        try (BufferedWriter w = new BufferedWriter(b)) {
            w.newLine();
        }
        return String.join(
                " | ",
                "lineSeparator=" + esc(System.lineSeparator()),
                "format=" + esc(String.format("%n")),
                "println=" + esc(s.toString()),
                "newLine=" + esc(b.toString()),
                "property=" + esc(System.getProperty("line.separator")),
                "file.separator=" + File.separator,
                "pathSeparator=" + File.pathSeparator,
                "charset=" + Charset.defaultCharset(),
                "tmpdir=" + System.getProperty("java.io.tmpdir"),
                "user.dir=" + System.getProperty("user.dir"),
                "absolute=" + new File("x").getAbsolutePath(),
                "path=" + Paths.get("x").toAbsolutePath(),
                "user.home=" + System.getProperty("user.home"));
    }

    private static String esc(String s) {
        return s.replace("\r", "\\r").replace("\n", "\\n");
    }

    public static final class Messages extends ListResourceBundle {
        @Override
        protected Object[][] getContents() {
            return new Object[][] {{"hello", "hi"}};
        }
    }

    /** A bundle cached for 50 ms: after a second, the cache asks the control again, on a JVM. */
    public static String bundleTimeToLive() throws Exception {
        int[] asked = {0};
        ResourceBundle.Control control = new ResourceBundle.Control() {
            @Override
            public long getTimeToLive(String baseName, Locale locale) {
                return 50;
            }

            @Override
            public boolean needsReload(
                    String baseName, Locale locale, String format, ClassLoader loader, ResourceBundle bundle, long loadTime) {
                asked[0]++;
                return true;
            }
        };
        String name = Messages.class.getName();
        ResourceBundle first = ResourceBundle.getBundle(name, Locale.ROOT, control);
        Thread.sleep(1_000);
        ResourceBundle second = ResourceBundle.getBundle(name, Locale.ROOT, control);
        return "reloaded " + (first != second) + ", asked " + asked[0];
    }

    /** A System.Logger: whose it is, and whether its level is the run's java.util.logging's. */
    public static String systemLogger() {
        System.Logger logger = System.getLogger("probe");
        boolean before = logger.isLoggable(System.Logger.Level.DEBUG);
        java.util.logging.Logger.getLogger("probe").setLevel(java.util.logging.Level.ALL);
        boolean after = logger.isLoggable(System.Logger.Level.DEBUG);
        return "debug before " + before + ", after " + after;
    }

    /** Each country's currency, as {@code Currency.getInstance(Locale)} gives it: a cutover goes by the clock. */
    public static String currencies() {
        java.util.TreeMap<String, String> m = new java.util.TreeMap<>();
        for (String country : Locale.getISOCountries()) {
            try {
                java.util.Currency c = java.util.Currency.getInstance(new Locale("", country));
                m.put(country, c == null ? "-" : c.getCurrencyCode());
            } catch (IllegalArgumentException e) {
                m.put(country, "?");
            }
        }
        return m.toString();
    }
}
