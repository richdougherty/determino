package nz.rd.determino.internal.settings;

import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The values an option takes, and their text: one parser and one printer per kind of value, shared by every surface
 * that reads or writes the option (the Java API by name, the annotations, the CLI, {@code describe()}). Immutable.
 *
 * <p>A parser throws what its value's own parser throws ({@code NumberFormatException}, say): the caller names the
 * option. Ranges are checked where the option is set, not here.
 *
 * @param <T> the values
 */
public final class Domain<T> {
    private final String name;
    private final Function<String, T> parse;
    private final Function<T, String> text;

    private Domain(String name, Function<String, T> parse, Function<T, String> text) {
        this.name = name;
        this.parse = parse;
        this.text = text;
    }

    /** A domain called {@code name} ("a whole number"), read by {@code parse} and written by {@code text}. */
    public static <T> Domain<T> of(String name, Function<String, T> parse, Function<T, String> text) {
        return new Domain<>(name, Objects.requireNonNull(parse), Objects.requireNonNull(text));
    }

    /** What its values are, for people: "a whole number". */
    public String name() {
        return name;
    }

    /**
     * The value {@code text} names, trimmed. A number it can't read is refused in the domain's own words, not
     * Java's ({@code processors=abc}: not "For input string: "abc"").
     */
    public T parse(String text) {
        try {
            return parse.apply(text.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + ", not " + text.trim(), e);
        }
    }

    /** The text of {@code value}, which {@link #parse} reads back. */
    public String text(T value) {
        return text.apply(value);
    }

    @Override
    public String toString() {
        return name;
    }

    // The domains.

    /** {@code true} or {@code false}. */
    public static final Domain<Boolean> BOOLEAN = of(
            "true or false",
            t -> switch (t) {
                case "true" -> true;
                case "false" -> false;
                default -> throw new IllegalArgumentException("true or false, not " + t);
            },
            String::valueOf);

    /** A whole number that fits an {@code int}. */
    public static final Domain<Integer> INT = of("a whole number", Integer::parseInt, String::valueOf);

    /** A whole number that fits a {@code long}. */
    public static final Domain<Long> LONG = of("a whole number", Long::parseLong, String::valueOf);

    /** A number, such as a probability ({@code 0.01}). */
    public static final Domain<Double> DOUBLE = of("a number", Double::parseDouble, String::valueOf);

    /** Any text, as given (trimmed): a value with a grammar of its own, which its setter reads. */
    public static final Domain<String> TEXT = of("text", t -> t, t -> t);

    /** A time zone's id ({@code Europe/Berlin}). */
    public static final Domain<ZoneId> ZONE = of("a time zone", ZoneId::of, ZoneId::toString);

    /** A language tag ({@code de-DE}). */
    public static final Domain<Locale> LOCALE = of("a language tag", Locale::forLanguageTag, Locale::toLanguageTag);

    /**
     * A duration: a whole number and a unit ({@code 500ms}, {@code 2s}; {@code ns}, {@code us}, {@code m}, {@code h}),
     * or ISO-8601 ({@code PT1S}).
     */
    public static final Domain<Duration> DURATION = of("a duration", Domain::duration, Duration::toString);

    /** A constant of {@code type}, by name in any case. */
    public static <E extends Enum<E>> Domain<E> of(Class<E> type) {
        return of(
                String.join(
                        ", ",
                        Arrays.stream(type.getEnumConstants()).map(Enum::name).toList()),
                t -> Enum.valueOf(type, t.toUpperCase(Locale.ROOT)),
                Enum::name);
    }

    /** {@code n} values of {@code element}, comma-separated ({@code 1ms,5ms}). */
    public static <E> Domain<List<E>> list(Domain<E> element, int n) {
        return of(
                n + " of " + element.name + ", comma-separated",
                t -> {
                    List<String> parts = list(t);
                    if (parts.size() != n) {
                        throw new IllegalArgumentException("give " + n + " values, comma-separated");
                    }
                    List<E> values = new ArrayList<>();
                    for (String p : parts) {
                        values.add(element.parse(p));
                    }
                    return List.copyOf(values);
                },
                values -> String.join(",", values.stream().map(element::text).toList()));
    }

    /** {@code text}'s comma-separated parts, trimmed, empty ones left out. */
    public static List<String> list(String text) {
        return Arrays.stream(text.split(","))
                .map(String::trim)
                .filter(x -> !x.isEmpty())
                .toList();
    }

    private static Duration duration(String text) {
        String v = text.trim();
        if (v.startsWith("P") || v.startsWith("p")) {
            return Duration.parse(v);
        }
        Matcher m = DURATION_TEXT.matcher(v);
        if (!m.matches()) {
            throw new IllegalArgumentException(
                    "a duration is a number and a unit (500ms, 2s), or ISO-8601 (PT1S), not " + text);
        }
        long n = Long.parseLong(m.group(1));
        return switch (m.group(2)) {
            case "ns" -> Duration.ofNanos(n);
            case "us" -> Duration.ofNanos(Math.multiplyExact(n, 1000));
            case "ms" -> Duration.ofMillis(n);
            case "s" -> Duration.ofSeconds(n);
            case "m" -> Duration.ofMinutes(n);
            default -> Duration.ofHours(n);
        };
    }

    private static final Pattern DURATION_TEXT = Pattern.compile("(\\d+)(ns|us|ms|s|m|h)");
}
