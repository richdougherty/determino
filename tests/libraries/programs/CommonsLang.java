import org.apache.commons.lang3.*; import org.apache.commons.lang3.builder.*; import org.apache.commons.lang3.time.*; import org.apache.commons.lang3.tuple.Pair;
public class CommonsLang {
    int x = 3; String s = "t"; public String toString() { return new ReflectionToStringBuilder(this, ToStringStyle.SHORT_PREFIX_STYLE).toString(); }
    public static void main(String[] a) throws Exception { System.out.println(StringUtils.capitalize("abc") + StringUtils.leftPad("7", 3, '0') + StringUtils.reverse("xyz") + " " + StringUtils.getLevenshteinDistance("kitten", "sitting")); System.out.println(new CommonsLang() + " " + Pair.of(1, "b") + " " + java.util.Arrays.toString(ArrayUtils.add(new int[] {1}, 2))); System.out.println(FastDateFormat.getInstance("yyyy-MM-dd HH:mm", java.util.TimeZone.getTimeZone("UTC"), java.util.Locale.ROOT).format(0L) + " " + DurationFormatUtils.formatDuration(3_661_000, "H:mm:ss") + " " + EqualsBuilder.reflectionEquals(new CommonsLang(), new CommonsLang())); }
}
