import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.DecimalFormat;
import java.text.MessageFormat;
import java.text.NumberFormat;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Scanner;
import java.util.UUID;
import java.util.stream.IntStream;

/** What needs the JDK's locales, time zones and security settings, all found by reflection; and parallel streams. */
public class Formats {
    public static void main(String[] args) throws Exception {
        System.out.printf("%d %5.2f %s %x %,d%n", 42, 3.14159, "hi", 255, 1234567);
        System.out.println(String.format("%08.3f|%-6s|%+d|%e|%b|%c|%10s|%.3s|%%|%o", 2.5, "ab", 7, 12345.678, true, 'c', "r", "abcdef", 8));
        System.out.println("%s and %2$s %1$s".formatted("a", "b") + String.format(Locale.GERMANY, " %,.2f", 1234.5));
        System.out.println(new DecimalFormat("#,##0.00").format(12345.678) + " " + new DecimalFormat("0.###E0").format(12345));
        System.out.println(NumberFormat.getPercentInstance(Locale.US).format(0.256) + " " + NumberFormat.getCurrencyInstance(Locale.US).format(-3.5));
        System.out.println(MessageFormat.format("{0} is {1} of {2}", "a", 3, 1234.5));
        System.out.println(new BigDecimal("2.345").setScale(2, RoundingMode.HALF_EVEN));

        Scanner s = new Scanner("12 abc 3.5 true\nline two\n0x1F");
        System.out.println(s.nextInt() + s.next() + s.nextDouble() + s.nextBoolean() + s.nextLine() + s.nextLine() + s.hasNextInt());

        LocalDate d = LocalDate.of(2024, 2, 28);
        System.out.println(d.plusDays(2) + " " + Duration.ofSeconds(3661) + " " + ChronoUnit.DAYS.between(d, d.plusYears(1)));
        System.out.println(d.format(DateTimeFormatter.ofPattern("EEEE, dd MMM yyyy")) + " " + DayOfWeek.MONDAY.getDisplayName(TextStyle.SHORT, Locale.FRANCE));
        System.out.println(LocalDateTime.parse("2024-03-31T01:30").atZone(ZoneId.of("Europe/Berlin")).plusHours(1));
        System.out.println(ZonedDateTime.of(2024, 7, 1, 12, 0, 0, 0, ZoneId.of("America/New_York")).format(DateTimeFormatter.RFC_1123_DATE_TIME));
        System.out.println(LocalDate.parse("01/02/2023", DateTimeFormatter.ofPattern("dd/MM/yyyy")));

        byte[] text = "determino".getBytes(StandardCharsets.UTF_8);
        for (String of : new String[] {"MD5", "SHA-1", "SHA-256", "SHA-512", "SHA3-256"}) {
            System.out.println(of + " " + HexFormat.of().formatHex(MessageDigest.getInstance(of).digest(text)));
        }
        System.out.println(UUID.nameUUIDFromBytes(text) + " " + Base64.getEncoder().encodeToString(text));
        System.out.println(IntStream.range(0, 1000).parallel().map(i -> i * i % 7).sum());
    }
}
