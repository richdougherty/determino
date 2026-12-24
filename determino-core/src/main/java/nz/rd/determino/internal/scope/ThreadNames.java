package nz.rd.determino.internal.scope;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Threads named by a pattern ({@code Sandbox.faults}, {@code Sandbox.interrupts}): globs on the thread's name,
 * comma-separated, where {@code *} is any run of characters and {@code ?} any one character. A glob that starts with {@code !} leaves threads out. A
 * thread is named if some glob that doesn't start with {@code !} matches it (or there is none) and no {@code !} glob
 * does: {@code *} is every thread, {@code worker-*} the workers, {@code !main} every thread but {@code main},
 * {@code pool-*,!pool-1-*} the pools' threads but the first pool's.
 */
public final class ThreadNames {
    /** Every thread. */
    public static final String ALL = "*";

    private ThreadNames() {}

    /** The threads {@code pattern} names, or an exception saying what a pattern is. */
    public static Predicate<String> parse(String pattern) {
        String p = pattern == null ? "" : pattern.trim();
        List<Pattern> in = new ArrayList<>();
        List<Pattern> out = new ArrayList<>();
        for (String g : p.split(",", -1)) {
            String t = g.trim();
            boolean not = t.startsWith("!");
            String glob = not ? t.substring(1).trim() : t;
            if (glob.isEmpty()) {
                throw new IllegalArgumentException(
                        "threads are named by globs on their names, comma-separated, * for any characters, ? for one and ! to"
                                + " leave out (\"*\", \"worker-*\", \"!main\"), not \"" + pattern + "\"");
            }
            (not ? out : in).add(glob(glob));
        }
        return name ->
                (in.isEmpty() || in.stream().anyMatch(x -> x.matcher(name).matches()))
                        && out.stream().noneMatch(x -> x.matcher(name).matches());
    }

    private static Pattern glob(String glob) {
        StringBuilder r = new StringBuilder();
        StringBuilder literal = new StringBuilder();
        for (char c : glob.toCharArray()) {
            if (c == '*' || c == '?') {
                if (literal.length() > 0) {
                    r.append(Pattern.quote(literal.toString()));
                    literal.setLength(0);
                }
                r.append(c == '*' ? ".*" : ".");
            } else {
                literal.append(c);
            }
        }
        if (literal.length() > 0) {
            r.append(Pattern.quote(literal.toString()));
        }
        return Pattern.compile(r.toString(), Pattern.DOTALL);
    }
}
