package nz.rd.determino.world;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Where the steps of some runs went: the result of {@link World#profile}. Printed, it is a table of the methods with the most
 * steps. A step is not time: code that takes many steps here may run quickly on a real JVM whose compiler optimizes much of it
 * out.
 *
 * @param samples the sampled steps, those of one kind in the same calls together, the most first
 */
public record Profile(List<Steps> samples) {
    /**
     * Steps of one kind that a thread took in the same calls.
     *
     * @param thread the thread's name
     * @param kind {@code own}, {@code load}, {@code store}, {@code swap}, {@code fence}, {@code lock}, or {@code system}
     * @param calls the methods, the outermost first
     * @param steps how many, estimated from the sample
     */
    public record Steps(String thread, String kind, List<String> calls, long steps) {}

    /** How many steps it was, estimated from the sample. */
    public long steps() {
        return samples.stream().mapToLong(Steps::steps).sum();
    }

    /** The steps of each method itself, the most first. */
    public Map<String, Long> bySelf() {
        return by(s -> s.calls().isEmpty() ? List.of() : List.of(s.calls().get(s.calls().size() - 1)));
    }

    /** The steps of each method with all that it called, the most first. */
    public Map<String, Long> byTotal() {
        return by(s -> new HashSet<>(s.calls()));
    }

    /** The steps of each thread, by its name, the most first. */
    public Map<String, Long> byThread() {
        return by(s -> List.of(s.thread()));
    }

    /** The steps of each kind, the most first. */
    public Map<String, Long> byKind() {
        return by(s -> List.of(s.kind()));
    }

    private Map<String, Long> by(Function<Steps, Collection<String>> keys) {
        Map<String, Long> all = new TreeMap<>();
        samples.forEach(s -> keys.apply(s).forEach(k -> all.merge(k, s.steps(), Long::sum)));
        return all.entrySet().stream().sorted(Map.Entry.comparingByValue(Comparator.reverseOrder()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, b) -> a, LinkedHashMap::new));
    }

    /** Saves the profile to a file for flame graph tools, with a line for each stack: {@code thread;outer;inner steps}. */
    public void save(Path file) throws IOException {
        Map<String, Long> stacks = new TreeMap<>();
        for (Steps s : samples) {
            List<String> names = new ArrayList<>(List.of(s.thread()));
            names.addAll(s.calls());
            stacks.merge(names.stream().map(n -> n.replace(";", ",")).collect(Collectors.joining(";")), s.steps(), Long::sum);
        }
        Files.writeString(file, stacks.entrySet().stream().map(e -> e.getKey() + " " + e.getValue() + "\n").collect(Collectors.joining()));
    }

    @Override
    public String toString() {
        long total = steps();
        if (total == 0) {
            return "no steps";
        }
        Function<Long, String> share = n -> String.format(Locale.ROOT, "%.1f%%", 100.0 * n / total);
        Map<String, Long> totals = byTotal();
        List<String> lines = new ArrayList<>();
        lines.add(String.format(Locale.ROOT, "%,d steps: ", total) + byKind().entrySet().stream()
                .map(e -> share.apply(e.getValue()) + " " + e.getKey()).collect(Collectors.joining(", ")));
        lines.add("    self   total  method");
        bySelf().entrySet().stream().limit(25).forEach(e -> lines.add(String.format("  %6s  %6s  %s",
                share.apply(e.getValue()), share.apply(totals.get(e.getKey())), e.getKey())));
        return String.join("\n", lines);
    }
}
