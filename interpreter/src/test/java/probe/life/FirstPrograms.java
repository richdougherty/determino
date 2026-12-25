package probe.life;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Scanner;
import java.util.concurrent.Callable;

/** What somebody new to the tool tries in the first hour, each a line or two: times, texts, input, a log, a file of the program's own. */
public final class FirstPrograms {
    private FirstPrograms() {}

    public static final Map<String, Callable<Object>> ALL = new LinkedHashMap<>();

    static {
        ALL.put("a city's time zone", () -> ZoneId.of("Europe/London"));
        ALL.put("a time in a city", () -> ZonedDateTime.of(2024, 3, 31, 1, 30, 0, 0, ZoneId.of("Europe/London")));
        ALL.put("a Date's text", () -> new Date(0).toString().startsWith("Thu Jan 01"));
        ALL.put("a Date's text in a concatenation", () -> ("" + new Date(86_400_000L * 200)).length());
        ALL.put("a Date to the day", () -> new java.text.SimpleDateFormat("yyyy-MM-dd").format(new Date(86_400_000L * 200)));
        ALL.put("a Date read", () -> new java.text.SimpleDateFormat("yyyy-MM-dd").parse("2024-05-06").getTime() % 60_000);
        ALL.put("a year by format", () -> String.format("%tY", 86_400_000L * 200));
        ALL.put("a date by format", () -> String.format("%tF %<tB %<tA", 86_400_000L * 200));
        ALL.put("a Calendar", () -> new java.util.GregorianCalendar(2024, 1, 29).get(java.util.Calendar.DAY_OF_WEEK));
        ALL.put("System.getLogger", () -> {
            System.getLogger("x").log(System.Logger.Level.INFO, "hi");
            return "logged";
        });
        ALL.put("java.util.logging", () -> {
            java.util.logging.Logger.getLogger("x").info("hi");
            return "logged";
        });
        ALL.put("a file beside the class", () -> FirstPrograms.class.getResourceAsStream("FirstPrograms.class").readNBytes(4)[0]);
        ALL.put("a file from the root", () -> FirstPrograms.class.getResourceAsStream("/probe/life/FirstPrograms.class") != null);
        ALL.put("a file by the loader", () -> FirstPrograms.class.getClassLoader().getResourceAsStream("probe/life/FirstPrograms.class").readAllBytes().length > 100);
        ALL.put("a file that isn't there", () -> FirstPrograms.class.getResourceAsStream("none.txt"));
        ALL.put("System.in is there", () -> System.in != null);
        ALL.put("numbers from a text", () -> new Scanner("12 13").nextInt());
        ALL.put("today", () -> LocalDate.now().getYear() > 1990);
        ALL.put("now", () -> LocalDateTime.now().getYear() > 1990);
        ALL.put("this instant", () -> Instant.now().isAfter(Instant.ofEpochSecond(700_000_000)));
        ALL.put("now in a city", () -> ZonedDateTime.now(ZoneId.of("Asia/Tokyo")).getOffset());
        ALL.put("the clocks agree", () -> {
            long before = System.currentTimeMillis();
            long now = Instant.now().toEpochMilli(), clock = java.time.Clock.systemUTC().millis();
            return before <= now && now <= clock && clock - before < 10_000;
        });
        ALL.put("time goes on", () -> {
            Instant before = Instant.now();
            Thread.sleep(20);
            long slept = java.time.Duration.between(before, Instant.now()).toMillis();
            return slept >= 19 && slept < 10_000;
        });
        ALL.put("numbers with commas", () -> String.format("%,d %.2f %x %e", 1234567, 1.5, 255, 1e5));
    }

    public static Object run(String name) {
        try {
            return "gives " + ALL.get(name).call();
        } catch (Throwable e) {
            return "throws " + e;
        }
    }

    /** All that a program reads from System.in, which has nothing in it. */
    public static Object input() throws java.io.IOException {
        java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
        return System.in.read() + " " + System.in.available() + " " + in.readLine() + " " + new Scanner(System.in).hasNextLine() + " " + System.in.readAllBytes().length;
    }
}
