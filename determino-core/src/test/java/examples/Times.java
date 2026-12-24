package examples;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** java.time in virtual time. */
public final class Times {
    private Times() {}

    public static String now() throws InterruptedException {
        Instant a = Instant.now();
        Thread.sleep(1500);
        Instant b = Instant.now();
        Clock utc = Clock.systemUTC();
        return a + " " + b + " " + java.time.Duration.between(a, b).toMillis() + "ms " + LocalDateTime.now() + " "
                + ZonedDateTime.now(ZoneId.of("Pacific/Auckland")).getZone() + " " + (utc.millis() >= b.toEpochMilli())
                // now(Clock) with a clock of the guest's own (here the system clock, held in a field): left as it is
                + " " + ZonedDateTime.now(utc).toInstant().equals(b);
    }

    /** Every other way java.time has to the time: the clocks it makes for a zone, and what day it is in a calendar. */
    public static String otherClocks() throws InterruptedException {
        Thread.sleep(129_661_001); // Midday in UTC; the next day in Auckland.
        ZoneId zone = ZoneId.of("Pacific/Auckland");
        java.time.chrono.Chronology any = java.time.chrono.ThaiBuddhistChronology.INSTANCE;
        return java.util.stream.Stream.of(
                        Clock.system(zone).instant(),
                        Clock.tickMillis(zone).instant(),
                        Clock.tickSeconds(zone).instant(),
                        Clock.tickMinutes(zone).instant(),
                        java.time.InstantSource.system().instant(),
                        java.time.chrono.IsoChronology.INSTANCE.dateNow(),
                        java.time.chrono.IsoChronology.INSTANCE.dateNow(zone),
                        java.time.chrono.JapaneseChronology.INSTANCE.dateNow(),
                        java.time.chrono.JapaneseChronology.INSTANCE.dateNow(zone),
                        java.time.chrono.MinguoChronology.INSTANCE.dateNow(),
                        java.time.chrono.MinguoChronology.INSTANCE.dateNow(zone),
                        java.time.chrono.ThaiBuddhistChronology.INSTANCE.dateNow(),
                        java.time.chrono.ThaiBuddhistChronology.INSTANCE.dateNow(zone),
                        java.time.chrono.HijrahChronology.INSTANCE.dateNow(),
                        java.time.chrono.HijrahChronology.INSTANCE.dateNow(zone),
                        any.dateNow(),
                        any.dateNow(zone))
                .map(String::valueOf)
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    /**
     * The JDK's older clocks, which read {@code System.currentTimeMillis()} in the JDK's own code: a new Date, a new
     * Calendar, the century a two-digit year is taken in, and a zip entry's time.
     */
    public static String legacy() throws Exception {
        java.util.TimeZone utc = java.util.TimeZone.getTimeZone("UTC");
        java.text.SimpleDateFormat yy = new java.text.SimpleDateFormat("yy", java.util.Locale.ROOT);
        yy.setTimeZone(utc);
        java.util.Calendar parsed = java.util.Calendar.getInstance(utc);
        parsed.setTime(yy.parse("25"));
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(bytes)) {
            zip.putNextEntry(new java.util.zip.ZipEntry("a"));
        }
        long entry = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray()))
                .getNextEntry()
                .getTime();
        return new java.util.Date().getTime() + " " + java.util.Calendar.getInstance(utc).getTimeInMillis() + " "
                + new java.util.GregorianCalendar(utc).get(java.util.Calendar.YEAR) + " " + parsed.get(java.util.Calendar.YEAR)
                + " " + entry;
    }
}
