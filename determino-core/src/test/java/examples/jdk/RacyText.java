package examples.jdk;

import java.text.FieldPosition;
import java.text.Format;
import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * The JDK's text classes that aren't thread-safe, shared by two threads without a lock: a {@code StringBuilder} both
 * append to, a {@code SimpleDateFormat} both format with (it keeps the date being formatted in a field of its own).
 */
public final class RacyText {
    private RacyText() {}

    public static String stringBuilder() throws InterruptedException {
        StringBuilder sb = new StringBuilder(2);
        Thread a = new Thread(() -> sb.append("ab"));
        Thread b = new Thread(() -> sb.append("cd"));
        a.start();
        b.start();
        a.join();
        b.join();
        return sb.length() + " " + sb;
    }

    public static String simpleDateFormat() throws InterruptedException {
        SimpleDateFormat f = new SimpleDateFormat("yyyy");
        String[] out = new String[2];
        Thread a = new Thread(() -> out[0] = f.format(new Date(0L)));
        Thread b = new Thread(() -> out[1] = f.format(new Date(40L * 366 * 24 * 3600 * 1000)));
        a.start();
        b.start();
        a.join();
        b.join();
        return out[0] + " " + out[1];
    }

    /**
     * One thread formats a date through each of the JDK's final methods that lead to a SimpleDateFormat's own: from
     * JDK 25 DateFormat.format(Date) and Format.format(Object) take a fast path for a format of java.text's own.
     */
    public static String formats() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy");
        Date d = new Date(0L);
        return f.format(d) + " " + ((Format) f).format(d) + " " + f.format(d, new StringBuffer(), new FieldPosition(0));
    }

    /** Ordinary single-threaded use, through the JDK's own code around them: the same with them inside as outside. */
    public static String everyday() throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append(1).append('c').append(2.5).append(3L).append(true).append((Object) null).append(new char[] {'x', 'y'});
        sb.append("é€").appendCodePoint(0x1F600).append(new StringBuffer("buf")).append(new StringBuilder("sb2"), 0, 2);
        sb.insert(0, "[").append(']').reverse().reverse();
        sb.deleteCharAt(1).delete(0, 0).replace(0, 1, "<").setCharAt(1, '!');
        String s = sb.toString();
        StringBuilder other = new StringBuilder(s);
        other.setLength(5);
        String joined = String.join("|", sb, other, "z") + "/" + sb + "/" + String.valueOf(other) + "/" + new String(other)
                + "/" + String.format("%s", other) + "/" + s.contentEquals(sb) + "/" + sb.compareTo(new StringBuilder(s))
                + "/" + sb.indexOf("buf") + "/" + sb.chars().sum() + "/" + java.util.regex.Pattern.compile("b.f").matcher(sb).find()
                + "/" + sb.substring(2, 4) + "/" + sb.capacity() + "/" + sb.codePointAt(sb.indexOf("\uD83D"));
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS zzz EEE MMMM", java.util.Locale.US);
        f.setTimeZone(java.util.TimeZone.getTimeZone("Pacific/Auckland"));
        String formatted = f.format(new Date(1_234_567_890_123L));
        Date parsed = new SimpleDateFormat("yyyy-MM-dd").parse("2024-02-29");
        java.text.DateFormat copy = (java.text.DateFormat) f.clone();
        return joined + "\n" + formatted + " " + parsed.getTime() + " " + f.toPattern() + " " + copy.equals(f)
                + " " + java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG, java.util.Locale.UK).format(new Date(0L))
                + " " + f.formatToCharacterIterator(new Date(0L)).getEndIndex();
    }
}
