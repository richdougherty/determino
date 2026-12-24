package nz.rd.determino;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import nz.rd.determino.internal.engine.EngineStats;
import nz.rd.determino.run.SearchResult;

/**
 * Whether the runs a search leaves out as others show that they would be pruned really would be, on every litmus
 * program under every memory model: they are made, and one that isn't pruned fails. For what a model's steps don't say
 * they touch, which the engine's toys ({@code ForesightCampaign}) know nothing of.
 *
 * <p>A {@code main}, not a test. {@code java -Ddetermino.internal.searchForesight=checked -cp target/classes:target/test-classes:...
 * nz.rd.determino.ForesightOnModelsCheck [seconds] [maxRuns] [first]}
 */
final class ForesightOnModelsCheck {
    private ForesightOnModelsCheck() {}

    private interface Search {
        SearchResult run() throws Exception;
    }

    private record Named(String name, Search search) {}

    public static void main(String[] args) throws Exception {
        if (!"checked".equals(System.getProperty("determino.internal.searchForesight"))) {
            throw new IllegalArgumentException("nothing is checked without -Ddetermino.internal.searchForesight=checked");
        }
        int seconds = args.length > 0 ? Integer.parseInt(args[0]) : 60;
        int cap = args.length > 1 ? Integer.parseInt(args[1]) : 5_000;
        int first = args.length > 2 ? Integer.parseInt(args[2]) : 0;
        List<Named> all = new ArrayList<>();
        for (int bound = 2; bound <= 3; bound++) {
            for (Class<?> c : new Class<?>[] {examples.litmus.Litmus.class, examples.litmus.ThreeThread.class}) {
                for (java.lang.reflect.Method m : c.getMethods()) {
                    if (m.getReturnType() != String.class || m.getParameterCount() != 0 || m.getName().equals("toString")) {
                        continue;
                    }
                    for (MemoryModel model : MemoryModel.values()) {
                        for (boolean loadBuffering : new boolean[] {false, true}) {
                            int b = bound;
                            all.add(new Named(
                                    m.getName() + " " + model + (loadBuffering ? ", load buffering" : "") + " bound " + bound,
                                    () -> {
                                        Scenario s = Scenario.of(c, m.getName()).memoryModel(model);
                                        return (loadBuffering ? s.loadBuffering() : s).search().bound(b).maxRuns(cap).run();
                                    }));
                        }
                    }
                }
            }
        }
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        AtomicInteger next = new AtomicInteger(first), refused = new AtomicInteger(), wrong = new AtomicInteger();
        AtomicLong made = new AtomicLong();
        ExecutorService pool = Executors.newCachedThreadPool();
        for (int i = 0; i < Runtime.getRuntime().availableProcessors(); i++) {
            pool.execute(() -> {
                int n;
                while (System.nanoTime() < end && (n = next.getAndIncrement()) < all.size()) {
                    try {
                        made.addAndGet(all.get(n).search().run().runs());
                    } catch (AssertionError e) {
                        wrong.incrementAndGet();
                        System.out.println("  WRONG " + all.get(n).name() + ": " + e.getMessage());
                    } catch (Exception e) {
                        refused.incrementAndGet(); // Load buffering under a model that has none.
                    }
                }
            });
        }
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.HOURS);
        System.out.println(first + " to " + Math.min(next.get(), all.size()) + " of " + all.size() + " searches (" + refused.get()
                + " refused): " + made.get() + " runs made, " + EngineStats.FORETOLD.sum() + " foretold, wrong for " + wrong.get());
    }
}
