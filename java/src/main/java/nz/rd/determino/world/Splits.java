package nz.rd.determino.world;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * A run in which some data arrived in one piece, and one for each way to divide it into TCP segments: the result of
 * {@link Client#eachSplit} and {@link Server.Connection#eachSplit}.
 *
 * @param baseline the outcome with the data in one piece
 * @param data the data
 * @param runs the runs with divided data, each on a copy of the world. The last one has every byte by itself
 * @param truncated whether the connection was closed after the first part, in place of the rest
 */
public record Splits<O>(O baseline, byte[] data, List<Split<O>> runs, boolean truncated) {
    /**
     * A run in which the data arrived in parts.
     *
     * @param at where it was cut, as offsets in bytes
     * @param outcome what the test's function returned; null if it threw
     * @param error what it threw, such as an {@link AssertionError}; null if it returned
     */
    public record Split<O>(List<Integer> at, O outcome, Throwable error) {
        private String shown() {
            return error != null ? error.toString() : FaultSweep.shown(outcome);
        }
    }

    /** Those of the runs whose outcome differs from the baseline, or that threw. */
    public List<Split<O>> different() {
        return runs.stream().filter(r -> r.error() != null || !Objects.deepEquals(r.outcome(), baseline)).toList();
    }

    /** The number of runs and the baseline, then each outcome that differs with its offsets, and the data around the first. */
    @Override
    public String toString() {
        List<Split<O>> different = different();
        List<String> lines = new ArrayList<>();
        lines.add((truncated ? "truncated " : "split ") + data.length + " bytes in " + runs.size() + " ways, one per run; "
                + different.size() + (different.size() == 1 ? " differs" : " differ") + " from the baseline " + FaultSweep.shown(baseline));
        Map<String, List<Split<O>>> grouped = new LinkedHashMap<>();
        different.forEach(r -> grouped.computeIfAbsent(r.shown(), o -> new ArrayList<>()).add(r));
        grouped.forEach((outcome, all) -> lines.add("at " + all.stream().limit(8).map(this::where).collect(Collectors.joining(", "))
                + (all.size() > 8 ? " and " + (all.size() - 8) + " more" : "") + ": " + outcome));
        if (!different.isEmpty() && different.get(0).at().size() == 1) {
            int at = different.get(0).at().get(0);
            String before = Exchange.shown(Arrays.copyOfRange(data, Math.max(at - 20, 0), at));
            String after = Exchange.shown(Arrays.copyOfRange(data, at, Math.min(at + 20, data.length)));
            lines.add("first: " + (at > 20 ? "..." : "") + '"' + before + "\" | \"" + after + '"' + (data.length - at > 20 ? "..." : ""));
        }
        return String.join("\n", lines);
    }

    private String where(Split<O> run) {
        boolean isEvery = run.at().size() > 1 && run.at().size() == data.length - 1;
        return isEvery ? "every byte" : run.at().stream().map(String::valueOf).collect(Collectors.joining("+"));
    }

    /** {@code cuts} is 0 to close the connection after the first part. No places: every one. */
    static <O> Splits<O> of(World world, BiConsumer<World, byte[]> write, Consumer<World> close, byte[] data,
            Function<? super World, ? extends O> outcome, int cuts, int... places) {
        int[] at = (places.length == 0 ? IntStream.range(1, data.length) : Arrays.stream(places).sorted().distinct()).toArray();
        if (at.length > 0 && (at[0] < 1 || at[at.length - 1] >= data.length)) {
            throw new IllegalArgumentException("places: offsets from 1 to " + (data.length - 1));
        }
        List<List<Integer>> ways = new ArrayList<>(), last = List.of(List.of());
        for (int n = 0; n < Math.max(cuts, 1); n++) {
            List<List<Integer>> next = new ArrayList<>();
            for (List<Integer> way : last) {
                int from = way.isEmpty() ? 0 : way.get(way.size() - 1);
                Arrays.stream(at).filter(i -> i > from).forEach(i -> next.add(append(way, i)));
            }
            ways.addAll(next);
            last = next;
        }
        List<Integer> every = Arrays.stream(at).boxed().toList();
        // With two bytes, or three and two cuts, this is one of them already.
        if (cuts > 0 && places.length == 0 && !every.isEmpty() && !ways.contains(every)) {
            ways.add(every);
        }
        O baseline;
        try (World copy = world.copy()) {
            write.accept(copy, data);
            baseline = outcome.apply(copy);
        }
        List<Split<O>> runs = new ArrayList<>();
        for (List<Integer> way : ways) {
            try (World copy = world.copy()) {
                FaultRun<O> came = FaultSweeps.run(Optional.empty(), "", copy, c -> {
                    int from = 0;
                    for (int to : append(way, data.length)) {
                        if (from > 0) {
                            // Each part is read before the next is sent.
                            c.run().holdTime().go();
                            if (cuts == 0) {
                                close.accept(c);
                                break;
                            }
                        }
                        write.accept(c, Arrays.copyOfRange(data, from, to));
                        from = to;
                    }
                    return outcome.apply(c);
                });
                runs.add(new Split<>(way, came.outcome(), came.error()));
            }
        }
        return new Splits<>(baseline, data.clone(), runs, cuts == 0);
    }

    private static List<Integer> append(List<Integer> way, int at) {
        List<Integer> longer = new ArrayList<>(way);
        longer.add(at);
        return longer;
    }
}
