package examples.memory;

import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.ProxySelector;
import java.util.Locale;
import java.util.TimeZone;
import java.util.function.BooleanSupplier;

/** Data handed over through a setting of the JVM's, which the JDK keeps in a volatile field or behind a lock. */
public class JvmSettings {
    int data;

    /** "0" and "1" are what is found in the data once the setting is seen; "-" if it isn't yet. */
    public static String handedOver(String through) throws InterruptedException {
        JvmSettings o = new JvmSettings();
        Runnable set;
        BooleanSupplier seen;
        switch (through) {
            case "Thread.setDefaultUncaughtExceptionHandler" -> {
                Thread.UncaughtExceptionHandler h = (t, e) -> {};
                set = () -> Thread.setDefaultUncaughtExceptionHandler(h);
                seen = () -> Thread.getDefaultUncaughtExceptionHandler() == h;
            }
            case "Thread.setUncaughtExceptionHandler" -> {
                Thread of = new Thread(() -> {});
                Thread.UncaughtExceptionHandler h = (t, e) -> {};
                set = () -> of.setUncaughtExceptionHandler(h);
                seen = () -> of.getUncaughtExceptionHandler() == h;
            }
            case "Locale.setDefault" -> {
                set = () -> Locale.setDefault(Locale.FRENCH);
                seen = () -> Locale.getDefault() == Locale.FRENCH;
            }
            case "TimeZone.setDefault" -> {
                TimeZone zone = TimeZone.getTimeZone("Asia/Tokyo");
                set = () -> TimeZone.setDefault(zone);
                seen = () -> TimeZone.getDefault().getID().equals("Asia/Tokyo");
            }
            case "CookieHandler.setDefault" -> {
                CookieHandler h = new CookieManager();
                set = () -> CookieHandler.setDefault(h);
                seen = () -> CookieHandler.getDefault() == h;
            }
            case "ProxySelector.setDefault" -> {
                ProxySelector s = ProxySelector.of(null);
                set = () -> ProxySelector.setDefault(s);
                seen = () -> ProxySelector.getDefault() == s;
            }
            case "System.setProperty" -> {
                set = () -> System.setProperty("a.setting", "set");
                seen = () -> System.getProperty("a.setting") != null;
            }
            default -> throw new IllegalArgumentException(through);
        }
        String[] found = {"-"};
        Thread reader = new Thread(() -> {
            if (seen.getAsBoolean()) {
                found[0] = "" + o.data;
            }
        });
        reader.start();
        o.data = 1;
        set.run();
        reader.join();
        return found[0];
    }

    /** What a thread's handler finds, set after the data while the thread runs: "-" if it ran before. */
    public static String handlerRun() throws InterruptedException {
        JvmSettings o = new JvmSettings();
        String[] found = {"-"};
        Thread failing = new Thread(() -> {
            throw new IllegalStateException();
        });
        failing.setUncaughtExceptionHandler((t, e) -> {});
        failing.start();
        o.data = 1;
        failing.setUncaughtExceptionHandler((t, e) -> found[0] = "" + o.data);
        failing.join();
        return found[0];
    }
}
