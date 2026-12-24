package examples.jdk;

import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.StringTokenizer;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Objects of the JDK's that aren't thread-safe and that two threads use at once: builders, matchers, iterators. */
public final class SharedText {
    private SharedText() {}

    interface Use {
        Object use() throws Exception;
    }

    private static final Object LOCK = new Object();
    private static StringBuilder kept;

    private static String two(Use one, Use other) throws InterruptedException {
        Object[] got = new Object[2];
        Thread a = new Thread(() -> got[0] = of(one), "a");
        Thread b = new Thread(() -> got[1] = of(other), "b");
        a.start();
        b.start();
        a.join();
        b.join();
        return got[0] + " " + got[1];
    }

    private static Object of(Use u) {
        try {
            return u.use();
        } catch (Exception e) {
            return e.getClass().getSimpleName();
        }
    }

    public static String appends() throws InterruptedException {
        StringBuilder sb = new StringBuilder();
        two(() -> sb.append("a"), () -> sb.append("b"));
        return sb.toString();
    }

    public static String field() throws InterruptedException {
        kept = new StringBuilder();
        two(() -> kept.append(1), () -> kept.length());
        return kept.toString();
    }

    public static String parameter() throws InterruptedException {
        StringBuilder sb = new StringBuilder("x");
        return two(() -> sb.charAt(0), () -> setTo(sb));
    }

    private static Object setTo(StringBuilder sb) {
        sb.setCharAt(0, 'y');
        return "set";
    }

    public static String sequence() throws InterruptedException {
        StringBuilder sb = new StringBuilder("x");
        CharSequence text = sb;
        return two(() -> text.length(), () -> sb.insert(0, "y").length());
    }

    public static String joined() throws InterruptedException {
        StringBuilder sb = new StringBuilder("x");
        return two(() -> "<" + sb + ">", () -> sb.append("y").length());
    }

    public static String copied() throws InterruptedException {
        StringBuilder sb = new StringBuilder("x");
        return two(() -> new String(sb), () -> sb.append("y").length());
    }

    public static String given() throws InterruptedException {
        StringBuilder sb = new StringBuilder("x");
        return two(() -> String.valueOf(sb), () -> sb.append("y").length());
    }

    public static String matcher() throws InterruptedException {
        Matcher m = Pattern.compile("[a-z]").matcher("ab");
        return two(() -> m.find(), () -> m.find());
    }

    public static String tail() throws InterruptedException {
        StringBuilder sb = new StringBuilder();
        return two(() -> Pattern.compile("b").matcher("abc").appendTail(sb).length(), () -> sb.length());
    }

    public static String listIterator() throws InterruptedException {
        Iterator<Integer> it = List.of(1, 2, 3).iterator();
        return two(it::hasNext, () -> it.next());
    }

    public static String arrayIterator() throws InterruptedException {
        Iterator<Integer> it = Arrays.asList(1, 2, 3).iterator();
        return two(() -> it.next(), () -> it.next());
    }

    public static String streamIterator() throws InterruptedException {
        Iterator<Integer> it = Stream.of(1, 2, 3).iterator();
        return two(() -> it.next(), () -> it.next());
    }

    public static String tokens() throws InterruptedException {
        StringTokenizer t = new StringTokenizer("a b c");
        return two(() -> t.nextToken(), () -> t.nextToken());
    }

    /** Its append is called through a method reference. */
    public static String reference() throws InterruptedException {
        StringBuilder sb = new StringBuilder();
        UnaryOperator<Object> add = sb::append;
        two(() -> add.apply("a"), () -> add.apply("b"));
        return sb.toString();
    }

    // ---- shared, and used one after the other or only read ----

    public static String locked() throws InterruptedException {
        StringBuilder sb = new StringBuilder();
        Use add = () -> {
            synchronized (LOCK) {
                return sb.append("a").length();
            }
        };
        two(add, add);
        return sb.toString();
    }

    public static String handedOver() throws InterruptedException {
        StringBuilder sb = new StringBuilder("a");
        Thread t = new Thread(() -> sb.append("b"));
        t.start();
        t.join();
        return sb.append("c").toString();
    }

    public static String readByBoth() throws InterruptedException {
        StringBuilder sb = new StringBuilder("ab");
        return two(() -> sb.length(), () -> "" + sb + sb.charAt(0));
    }

    public static String eachItsOwn() throws InterruptedException {
        Use own = () -> {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 3; i++) {
                sb.append(i).append(',');
            }
            Matcher m = Pattern.compile("[0-9]").matcher(sb);
            int n = 0;
            while (m.find()) {
                n += m.group().length();
            }
            return n + sb.toString();
        };
        return two(own, own);
    }
}
