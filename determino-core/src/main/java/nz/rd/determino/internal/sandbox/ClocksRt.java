package nz.rd.determino.internal.sandbox;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.chrono.ChronoLocalDate;
import java.time.chrono.Chronology;
import java.time.chrono.HijrahChronology;
import java.time.chrono.HijrahDate;
import java.time.chrono.IsoChronology;
import java.time.chrono.JapaneseChronology;
import java.time.chrono.JapaneseDate;
import java.time.chrono.MinguoChronology;
import java.time.chrono.MinguoDate;
import java.time.chrono.ThaiBuddhistChronology;
import java.time.chrono.ThaiBuddhistDate;
import nz.rd.determino.internal.jdk.JdkClasses;

/**
 * Hooks for {@code java.time}'s ways to the time where none gives a clock: {@code X.now()}, the clocks that {@code Clock} and
 * {@code InstantSource} make, and a chronology's {@code dateNow}. All of the run's virtual clock ({@link SystemRt#clockIn}).
 */
public final class ClocksRt {
    private ClocksRt() {}

    @InsteadOf("java.time.Clock.system")
    public static Clock system(ZoneId zone) {
        return SystemRt.clockIn(zone);
    }

    @InsteadOf("java.time.Clock.tickMillis")
    public static Clock tickMillis(ZoneId zone) {
        return Clock.tick(SystemRt.clockIn(zone), Duration.ofMillis(1));
    }

    @InsteadOf("java.time.Clock.tickSeconds")
    public static Clock tickSeconds(ZoneId zone) {
        return Clock.tick(SystemRt.clockIn(zone), Duration.ofSeconds(1));
    }

    @InsteadOf("java.time.Clock.tickMinutes")
    public static Clock tickMinutes(ZoneId zone) {
        return Clock.tick(SystemRt.clockIn(zone), Duration.ofMinutes(1));
    }

    /** {@code InstantSource.system()}. */
    @InsteadOf("java.time.InstantSource.system")
    public static InstantSource system() {
        return SystemRt.utcClock();
    }

    /** A chronology of any kind: one of the program's own that has its own {@code dateNow()} is asked for it. */
    @InsteadOf("java.time.chrono.Chronology#dateNow")
    public static ChronoLocalDate dateNow(Chronology c) {
        return own(c) ? c.dateNow() : c.dateNow(SystemRt.clock());
    }

    @InsteadOf("java.time.chrono.Chronology#dateNow")
    public static ChronoLocalDate dateNow(Chronology c, ZoneId zone) {
        return own(c, ZoneId.class) ? c.dateNow(zone) : c.dateNow(SystemRt.clockIn(zone));
    }

    private static boolean own(Chronology c, Class<?>... types) {
        try {
            return !JdkClasses.isJdk(c.getClass().getMethod("dateNow", types).getDeclaringClass());
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e); // Chronology has both.
        }
    }

    @InsteadOf("java.time.chrono.IsoChronology#dateNow")
    public static LocalDate dateNow(IsoChronology c) {
        return c.dateNow(SystemRt.clock());
    }

    @InsteadOf("java.time.chrono.IsoChronology#dateNow")
    public static LocalDate dateNow(IsoChronology c, ZoneId zone) {
        return c.dateNow(SystemRt.clockIn(zone));
    }

    @InsteadOf("java.time.chrono.JapaneseChronology#dateNow")
    public static JapaneseDate dateNow(JapaneseChronology c) {
        return c.dateNow(SystemRt.clock());
    }

    @InsteadOf("java.time.chrono.JapaneseChronology#dateNow")
    public static JapaneseDate dateNow(JapaneseChronology c, ZoneId zone) {
        return c.dateNow(SystemRt.clockIn(zone));
    }

    @InsteadOf("java.time.chrono.MinguoChronology#dateNow")
    public static MinguoDate dateNow(MinguoChronology c) {
        return c.dateNow(SystemRt.clock());
    }

    @InsteadOf("java.time.chrono.MinguoChronology#dateNow")
    public static MinguoDate dateNow(MinguoChronology c, ZoneId zone) {
        return c.dateNow(SystemRt.clockIn(zone));
    }

    @InsteadOf("java.time.chrono.ThaiBuddhistChronology#dateNow")
    public static ThaiBuddhistDate dateNow(ThaiBuddhistChronology c) {
        return c.dateNow(SystemRt.clock());
    }

    @InsteadOf("java.time.chrono.ThaiBuddhistChronology#dateNow")
    public static ThaiBuddhistDate dateNow(ThaiBuddhistChronology c, ZoneId zone) {
        return c.dateNow(SystemRt.clockIn(zone));
    }

    @InsteadOf("java.time.chrono.HijrahChronology#dateNow")
    public static HijrahDate dateNow(HijrahChronology c) {
        return c.dateNow(SystemRt.clock());
    }

    @InsteadOf("java.time.chrono.HijrahChronology#dateNow")
    public static HijrahDate dateNow(HijrahChronology c, ZoneId zone) {
        return c.dateNow(SystemRt.clockIn(zone));
    }

    // X.now() and X.now(zone); X.now(clock) is asked of the clock the program gives.

    @InsteadOf("java.time.Instant.now")
    public static Instant nowInstant() {
        return Instant.now(SystemRt.utcClock());
    }

    @InsteadOf("java.time.LocalDate.now")
    public static LocalDate nowLocalDate() {
        return LocalDate.now(SystemRt.clock());
    }

    @InsteadOf("java.time.LocalDate.now")
    public static LocalDate nowLocalDate(ZoneId zone) {
        return LocalDate.now(SystemRt.clockIn(zone));
    }

    @InsteadOf("java.time.LocalDateTime.now")
    public static LocalDateTime nowLocalDateTime() {
        return LocalDateTime.now(SystemRt.clock());
    }

    @InsteadOf("java.time.LocalDateTime.now")
    public static LocalDateTime nowLocalDateTime(ZoneId zone) {
        return LocalDateTime.now(SystemRt.clockIn(zone));
    }

    @InsteadOf("java.time.LocalTime.now")
    public static LocalTime nowLocalTime() {
        return LocalTime.now(SystemRt.clock());
    }

    @InsteadOf("java.time.LocalTime.now")
    public static LocalTime nowLocalTime(ZoneId zone) {
        return LocalTime.now(SystemRt.clockIn(zone));
    }

    @InsteadOf("java.time.MonthDay.now")
    public static MonthDay nowMonthDay() {
        return MonthDay.now(SystemRt.clock());
    }

    @InsteadOf("java.time.MonthDay.now")
    public static MonthDay nowMonthDay(ZoneId zone) {
        return MonthDay.now(SystemRt.clockIn(zone));
    }

    @InsteadOf("java.time.OffsetDateTime.now")
    public static OffsetDateTime nowOffsetDateTime() {
        return OffsetDateTime.now(SystemRt.clock());
    }

    @InsteadOf("java.time.OffsetDateTime.now")
    public static OffsetDateTime nowOffsetDateTime(ZoneId zone) {
        return OffsetDateTime.now(SystemRt.clockIn(zone));
    }

    @InsteadOf("java.time.OffsetTime.now")
    public static OffsetTime nowOffsetTime() {
        return OffsetTime.now(SystemRt.clock());
    }

    @InsteadOf("java.time.OffsetTime.now")
    public static OffsetTime nowOffsetTime(ZoneId zone) {
        return OffsetTime.now(SystemRt.clockIn(zone));
    }

    @InsteadOf("java.time.Year.now")
    public static Year nowYear() {
        return Year.now(SystemRt.clock());
    }

    @InsteadOf("java.time.Year.now")
    public static Year nowYear(ZoneId zone) {
        return Year.now(SystemRt.clockIn(zone));
    }

    @InsteadOf("java.time.YearMonth.now")
    public static YearMonth nowYearMonth() {
        return YearMonth.now(SystemRt.clock());
    }

    @InsteadOf("java.time.YearMonth.now")
    public static YearMonth nowYearMonth(ZoneId zone) {
        return YearMonth.now(SystemRt.clockIn(zone));
    }

    @InsteadOf("java.time.ZonedDateTime.now")
    public static ZonedDateTime nowZonedDateTime() {
        return ZonedDateTime.now(SystemRt.clock());
    }

    @InsteadOf("java.time.ZonedDateTime.now")
    public static ZonedDateTime nowZonedDateTime(ZoneId zone) {
        return ZonedDateTime.now(SystemRt.clockIn(zone));
    }

    @InsteadOf("java.time.chrono.HijrahDate.now")
    public static HijrahDate nowHijrahDate() {
        return HijrahDate.now(SystemRt.clock());
    }

    @InsteadOf("java.time.chrono.HijrahDate.now")
    public static HijrahDate nowHijrahDate(ZoneId zone) {
        return HijrahDate.now(SystemRt.clockIn(zone));
    }

    @InsteadOf("java.time.chrono.JapaneseDate.now")
    public static JapaneseDate nowJapaneseDate() {
        return JapaneseDate.now(SystemRt.clock());
    }

    @InsteadOf("java.time.chrono.JapaneseDate.now")
    public static JapaneseDate nowJapaneseDate(ZoneId zone) {
        return JapaneseDate.now(SystemRt.clockIn(zone));
    }

    @InsteadOf("java.time.chrono.MinguoDate.now")
    public static MinguoDate nowMinguoDate() {
        return MinguoDate.now(SystemRt.clock());
    }

    @InsteadOf("java.time.chrono.MinguoDate.now")
    public static MinguoDate nowMinguoDate(ZoneId zone) {
        return MinguoDate.now(SystemRt.clockIn(zone));
    }

    @InsteadOf("java.time.chrono.ThaiBuddhistDate.now")
    public static ThaiBuddhistDate nowThaiBuddhistDate() {
        return ThaiBuddhistDate.now(SystemRt.clock());
    }

    @InsteadOf("java.time.chrono.ThaiBuddhistDate.now")
    public static ThaiBuddhistDate nowThaiBuddhistDate(ZoneId zone) {
        return ThaiBuddhistDate.now(SystemRt.clockIn(zone));
    }
}
