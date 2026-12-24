package examples.env;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;

/** What a program learns about the machine it runs on: its processors, time zone, locale and default charset. */
public final class HostFacts {
    private HostFacts() {}

    public static String processors() {
        return "cpus=" + Runtime.getRuntime().availableProcessors();
    }

    /** What JDK code sizes itself by: the common pool's parallelism, and where an {@code *Async} without a pool runs. */
    public static String pools() throws Exception {
        String async = CompletableFuture.supplyAsync(() -> Thread.currentThread().getName()).get();
        return "parallelism=" + ForkJoinPool.getCommonPoolParallelism() + " async=" + (async.startsWith("ForkJoinPool") ? "pool" : "own thread");
    }

    public static String locale() {
        return "zone=" + java.util.TimeZone.getDefault().getID() + " locale=" + java.util.Locale.getDefault().toLanguageTag()
                + " charset=" + java.nio.charset.Charset.defaultCharset().name() + " props=" + System.getProperty("user.timezone") + ","
                + System.getProperty("user.language") + "," + System.getProperty("file.encoding");
    }

    /** What the JDK's own code makes of the default zone and locale, where the program gives neither. */
    public static String inUse() throws Exception {
        java.util.Date epoch = new java.util.Date(0);
        String date = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm z").format(epoch);
        String calendar = java.util.Calendar.getInstance().getTimeZone().getID();
        String number = String.format("%.1f", 1.5);
        String upper = "title".toUpperCase();
        String day = java.time.format.DateTimeFormatter.ofPattern("EEEE").format(java.time.LocalDate.of(2000, 1, 1));
        long offset = java.time.Duration.between(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC), java.time.LocalDateTime.now()).toHours();
        return String.join(" ", date, calendar, number, upper, day, "offset=" + offset, "zoneId=" + java.time.ZoneId.systemDefault());
    }

    /** Sets the default zone and locale: the run's own, the next run's as the scenario says. */
    public static String setDefaults() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Tokyo"));
        java.util.Locale.setDefault(java.util.Locale.FRANCE);
        return "zone=" + java.util.TimeZone.getDefault().getID() + " " + String.format("%.1f", 1.5) + " "
                + new java.text.SimpleDateFormat("HH:mm").format(new java.util.Date(0));
    }
}
