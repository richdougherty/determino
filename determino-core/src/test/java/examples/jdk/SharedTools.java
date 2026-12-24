package examples.jdk;

import java.nio.ByteBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.text.BreakIterator;
import java.text.ChoiceFormat;
import java.text.DateFormat;
import java.text.DecimalFormat;
import java.text.FieldPosition;
import java.text.Format;
import java.text.MessageFormat;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.DoubleSummaryStatistics;
import java.util.Formatter;
import java.util.IntSummaryStatistics;
import java.util.LongSummaryStatistics;
import java.util.Scanner;
import java.util.SimpleTimeZone;
import java.util.SplittableRandom;
import java.util.TimeZone;
import java.util.zip.CRC32;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Two threads use one of the JDK's objects that aren't thread-safe and aren't collections: a date format, a digest... */
public final class SharedTools {
    private SharedTools() {}

    /** An object, a use that changes it, and one that only reads it; null if none does. */
    record Tool(Object it, Runnable change, Runnable read) {}

    static Tool tool(String of) throws GeneralSecurityException {
        return switch (of) {
            case "SimpleDateFormat" -> {
                SimpleDateFormat f = new SimpleDateFormat("yyyy");
                yield new Tool(f, () -> f.format(new Date(0)), f::toPattern);
            }
            case "DateFormat" -> {
                DateFormat f = DateFormat.getDateInstance();
                yield new Tool(f, () -> f.format(new Date(0)), f::isLenient);
            }
            case "Format" -> {
                Format f = new DecimalFormat("0");
                yield new Tool(f, () -> f.format(1), () -> ((DecimalFormat) f).toPattern());
            }
            case "DecimalFormat" -> {
                DecimalFormat f = new DecimalFormat("0");
                yield new Tool(f, () -> f.format(1), f::toPattern);
            }
            case "NumberFormat" -> {
                NumberFormat f = NumberFormat.getInstance();
                yield new Tool(f, () -> f.format(1.5), f::isGroupingUsed);
            }
            case "MessageFormat" -> {
                MessageFormat f = new MessageFormat("{0}");
                yield new Tool(f, () -> f.format(new Object[] {1}), f::toPattern);
            }
            case "ChoiceFormat" -> { // Formatting with one changes nothing in it.
                NumberFormat f = new ChoiceFormat("0#none|1#some");
                yield new Tool(f, () -> ((ChoiceFormat) f).applyPattern("0#few"), () -> f.format(1));
            }
            case "Date" -> {
                Date d = new Date(0);
                yield new Tool(d, () -> d.setTime(1), d::getTime);
            }
            case "Timestamp" -> {
                Timestamp t = new Timestamp(0);
                yield new Tool(t, () -> t.setNanos(1), t::getNanos);
            }
            case "Calendar" -> {
                Calendar c = Calendar.getInstance();
                yield new Tool(c, () -> c.add(Calendar.DAY_OF_MONTH, 1), () -> c.get(Calendar.YEAR));
            }
            case "TimeZone" -> {
                TimeZone z = new SimpleTimeZone(0, "here");
                yield new Tool(z, () -> z.setRawOffset(1), z::getRawOffset);
            }
            case "Scanner" -> {
                Scanner s = new Scanner("1 2 3");
                yield new Tool(s, s::nextInt, s::radix);
            }
            case "Formatter" -> {
                Formatter f = new Formatter();
                yield new Tool(f, () -> f.format("%d", 1), f::toString);
            }
            case "IntSummaryStatistics" -> {
                IntSummaryStatistics s = new IntSummaryStatistics();
                yield new Tool(s, () -> s.accept(1), s::getMax);
            }
            case "LongSummaryStatistics" -> {
                LongSummaryStatistics s = new LongSummaryStatistics();
                yield new Tool(s, () -> s.accept(1), s::getSum);
            }
            case "DoubleSummaryStatistics" -> {
                DoubleSummaryStatistics s = new DoubleSummaryStatistics();
                yield new Tool(s, () -> s.combine(new DoubleSummaryStatistics()), s::getAverage);
            }
            case "SplittableRandom" -> {
                SplittableRandom r = new SplittableRandom(1);
                yield new Tool(r, r::nextInt, null);
            }
            case "BreakIterator" -> {
                BreakIterator b = BreakIterator.getWordInstance();
                b.setText("a b c");
                yield new Tool(b, b::next, b::current);
            }
            case "CharsetDecoder" -> {
                CharsetDecoder d = StandardCharsets.UTF_8.newDecoder();
                yield new Tool(d, d::reset, d::charset);
            }
            case "MessageDigest" -> {
                MessageDigest d = MessageDigest.getInstance("SHA-256");
                yield new Tool(d, () -> d.update((byte) 1), d::getAlgorithm);
            }
            case "Mac" -> {
                Mac m = Mac.getInstance("HmacSHA256");
                m.init(new SecretKeySpec(new byte[] {1}, "HmacSHA256"));
                yield new Tool(m, () -> m.update((byte) 1), m::getMacLength);
            }
            case "CRC32" -> {
                CRC32 c = new CRC32();
                yield new Tool(c, () -> c.update(1), c::getValue);
            }
            default -> throw new IllegalArgumentException(of);
        };
    }

    /** {@code how}: "changes", "changeAndRead", "locked", "reads", "handedOver", or "own": each thread one of its own. */
    public static String use(String of, String asked) throws Exception {
        String how = asked;
        Tool t = tool(of);
        if (t.read() == null && (how.equals("reads") || how.equals("changeAndRead"))) {
            how = asked.equals("reads") ? "own" : "changes";
        }
        Tool other = how.equals("own") ? tool(of) : t;
        Object lock = new Object();
        Runnable one = how.equals("reads") ? t.read() : t.change();
        Runnable two = how.equals("changeAndRead") || how.equals("reads") ? other.read() : other.change();
        Thread a = new Thread(how.equals("locked") ? under(lock, one) : one, "a");
        Thread b = new Thread(how.equals("locked") ? under(lock, two) : two, "b");
        a.start();
        if (how.equals("handedOver")) {
            a.join();
        }
        b.start();
        a.join();
        b.join();
        return "ok";
    }

    private static Runnable under(Object lock, Runnable use) {
        return () -> {
            synchronized (lock) {
                use.run();
            }
        };
    }

    // ---- the usual ways to share a format ----

    private static final DateFormat SHARED = new SimpleDateFormat("yyyy-MM-dd");
    private static final ThreadLocal<DateFormat> EACH = ThreadLocal.withInitial(() -> new SimpleDateFormat("yyyy-MM-dd"));

    /** In a static field, or one for each thread. */
    public static String day(boolean each) throws InterruptedException {
        String[] got = new String[2];
        Thread t = new Thread(() -> got[1] = (each ? EACH.get() : SHARED).format(new Date(86_400_000)));
        t.start();
        got[0] = (each ? EACH.get() : SHARED).format(new Date(0));
        t.join();
        return got[0] + " " + got[1];
    }

    /** A format of the program's own, which takes a lock in what it overrides. */
    static final class Locked extends SimpleDateFormat {
        Locked() {
            super("yyyy");
        }

        @Override
        public synchronized StringBuffer format(Date date, StringBuffer to, FieldPosition at) {
            return super.format(date, to, at);
        }
    }

    public static String subclass() throws InterruptedException {
        DateFormat f = new Locked();
        Thread t = new Thread(() -> f.format(new Date(0)));
        t.start();
        String got = f.format(new Date(0));
        t.join();
        return got;
    }

    /** A buffer that two threads write at places of their own. */
    public static int buffer() throws InterruptedException {
        ByteBuffer b = ByteBuffer.allocate(8);
        Thread t = new Thread(() -> b.putInt(0, 1));
        t.start();
        b.putInt(4, 2);
        t.join();
        return b.getInt(0) + b.getInt(4);
    }
}
