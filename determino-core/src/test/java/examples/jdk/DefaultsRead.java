package examples.jdk;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.security.Security;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.Callable;
import javax.imageio.ImageIO;

/**
 * One thread sets something that belongs to the process, once the other has begun; the other then reads it, right after a
 * step that touches nothing the two share (its first use of a class that is ready).
 */
public final class DefaultsRead {
    private DefaultsRead() {}

    private static final class Ready {
        static final long NOW = System.nanoTime();

        static void use() {}
    }

    private static volatile boolean begun;
    private static volatile int after;
    private static String got;

    private static String race(Callable<Object> read, Runnable set) throws InterruptedException {
        begun = false;
        Ready.use();
        Thread reader = new Thread(() -> {
            begun = true;
            Ready.use();
            try {
                got = String.valueOf(read.call());
            } catch (Exception e) {
                got = e.getClass().getSimpleName();
            }
            after = 1;
            after = 2;
        });
        Thread setter = new Thread(() -> {
            if (begun) {
                set.run();
            }
            after = 3;
        });
        reader.start();
        setter.start();
        reader.join();
        setter.join();
        return got;
    }

    public static String out() throws InterruptedException {
        PrintStream mine = new PrintStream(new ByteArrayOutputStream());
        return race(() -> System.out == mine, () -> System.setOut(mine));
    }

    public static String err() throws InterruptedException {
        PrintStream mine = new PrintStream(new ByteArrayOutputStream());
        return race(() -> System.err == mine, () -> System.setErr(mine));
    }

    public static String in() throws InterruptedException {
        InputStream mine = new ByteArrayInputStream(new byte[1]);
        return race(() -> System.in == mine, () -> System.setIn(mine));
    }

    public static String locale() throws InterruptedException {
        return race(() -> String.format("%.1f", 1.5).equals("1,5"), () -> Locale.setDefault(Locale.FRANCE));
    }

    public static String zone() throws InterruptedException {
        TimeZone tokyo = TimeZone.getTimeZone("Asia/Tokyo");
        return race(
                () -> new java.util.Date(0).toString().contains("09:00"), () -> TimeZone.setDefault(tokyo));
    }

    public static String zoneProperty() throws InterruptedException {
        return race(
                () -> TimeZone.getDefault().getID().equals("Asia/Tokyo"),
                () -> System.setProperty("user.timezone", "Asia/Tokyo"));
    }

    public static String directory() throws InterruptedException {
        return race(
                () -> new File("a").getAbsolutePath().equals("/there/a"), () -> System.setProperty("user.dir", "/there"));
    }

    public static String property() throws InterruptedException {
        return race(() -> System.getProperty("a.key") != null, () -> System.getProperties().setProperty("a.key", "b"));
    }

    public static String properties() throws InterruptedException {
        return race(() -> System.getProperties().getProperty("a.key") != null, () -> System.setProperty("a.key", "b"));
    }

    public static String integer() throws InterruptedException {
        return race(() -> Integer.getInteger("a.key") != null, () -> System.setProperty("a.key", "1"));
    }

    @SuppressWarnings("deprecation")
    public static String urls() throws InterruptedException {
        return race(
                () -> {
                    try {
                        return new URL("mine:there") != null;
                    } catch (MalformedURLException e) {
                        return false;
                    }
                },
                () -> URL.setURLStreamHandlerFactory(protocol -> !protocol.equals("mine")
                        ? null
                        : new URLStreamHandler() {
                            @Override
                            protected URLConnection openConnection(URL u) {
                                return null;
                            }
                        }));
    }

    public static String security() throws InterruptedException {
        return race(() -> Security.getProperty("a.key") != null, () -> Security.setProperty("a.key", "b"));
    }

    public static String redirects() throws InterruptedException {
        return race(() -> !HttpURLConnection.getFollowRedirects(), () -> HttpURLConnection.setFollowRedirects(false));
    }

    public static String caches() throws InterruptedException {
        return race(
                () -> !URLConnection.getDefaultUseCaches("http"),
                () -> URLConnection.setDefaultUseCaches("http", false));
    }

    public static String images() throws InterruptedException {
        return race(ImageIO::getUseCache, () -> ImageIO.setUseCache(true));
    }

    public static String handler() throws InterruptedException {
        return race(
                () -> Thread.getDefaultUncaughtExceptionHandler() != null,
                () -> Thread.setDefaultUncaughtExceptionHandler((t, e) -> {}));
    }

    public static String formatter() throws InterruptedException {
        return race(
                () -> System.getLogger("a").isLoggable(System.Logger.Level.DEBUG),
                () -> java.util.logging.Logger.getLogger("").setLevel(java.util.logging.Level.ALL));
    }
}
