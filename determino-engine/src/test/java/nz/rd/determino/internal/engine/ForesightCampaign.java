package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import nz.rd.determino.internal.engine.EngineStats;

/**
 * A wider look for a run that {@link Siblings} says would be pruned and isn't: {@link ReductionCampaign}'s programs,
 * every foretold run made and looked at ({@link Explorer.Foresight#CHECKED}). {@code main} takes programs in turn from
 * every shape until its time is up, and prints how many runs were foretold and the first programs it was wrong about.
 *
 * <p>Run: {@code java [-Dbusy=true] -cp target/classes:target/test-classes nz.rd.determino.internal.engine.ForesightCampaign [seconds] [maxBound] [mode,...] [first seed]}.
 */
final class ForesightCampaign {
    private ForesightCampaign() {}

    private static final int CAP = 20_000;

    /** What is wrong with the foresight on this program, or null; adds up runs made and foretold. */
    static String wrong(ReductionCampaign.Shape s, long seed, int bound, boolean busy, AtomicLong made) {
        List<List<ReductionCampaign.Insn>> code = ReductionCampaign.code(seed, s);
        try {
            made.addAndGet(Explorer.of(ReductionCampaign.program(code, s))
                    .bound(bound)
                    .maxRuns(CAP)
                    .foresight(Explorer.Foresight.CHECKED)
                    .configure(c -> busy ? c.busyTime(true) : c)
                    .run()
                    .runs());
            return null;
        } catch (AssertionError e) {
            return s + " bound " + bound + " seed " + seed + ReductionCampaign.show(code) + "\n    " + e.getMessage();
        }
    }

    public static void main(String[] args) throws Exception {
        int seconds = args.length > 0 ? Integer.parseInt(args[0]) : 60;
        int maxBound = args.length > 1 ? Integer.parseInt(args[1]) : 3;
        String[] modes = args.length > 2 ? args[2].split(",") : new String[] {"default", "agents", "handovers", "machine", "spin"};
        long first = args.length > 3 ? Long.parseLong(args[3]) : 0;
        List<ReductionCampaign.Shape> shapes = new ArrayList<>();
        for (String mode : modes) {
            shapes.addAll(List.of(ReductionCampaign.shapes(mode)));
        }
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        AtomicLong next = new AtomicLong(), made = new AtomicLong(), wrong = new AtomicLong();
        EngineStats.reset();
        ExecutorService pool = Executors.newCachedThreadPool();
        for (int i = 0; i < Runtime.getRuntime().availableProcessors(); i++) {
            pool.execute(() -> {
                while (System.nanoTime() < end) {
                    long n = next.getAndIncrement();
                    ReductionCampaign.Shape s = shapes.get((int) (n % shapes.size()));
                    n /= shapes.size();
                    String w = wrong(s, first + n / maxBound, 1 + (int) (n % maxBound), Boolean.getBoolean("busy"), made);
                    if (w != null && wrong.incrementAndGet() <= 5) {
                        System.out.println("  WRONG " + w);
                    }
                }
            });
        }
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.HOURS);
        System.out.println(shapes.size() + " shapes, " + next.get() + " program-bounds: " + made.get() + " runs made, "
                + EngineStats.FORETOLD.sum() + " foretold, wrong for " + wrong.get());
    }
}
