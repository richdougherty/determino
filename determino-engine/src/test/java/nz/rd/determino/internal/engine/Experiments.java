package nz.rd.determino.internal.engine;

import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;

/** The engine's experiments, printed: run with {@code java ... nz.rd.determino.internal.engine.Experiments}. */
final class Experiments {
    private Experiments() {}

    static Map<String, Integer> sweep(Body p, int seeds, double switchP) {
        Map<String, Integer> counts = new TreeMap<>();
        for (int s = 0; s < seeds; s++) {
            counts.merge(Engine.run(p, new Config(Oracle.random(s, switchP))).label(), 1, Integer::sum);
        }
        return counts;
    }

    public static void main(String[] args) {
        if (args.length > 0) {
            reduction();
            return;
        }
        System.out.println("== 1. replay and shrinking: a lost update ==");
        Body counter = Programs.racyCounter(3);
        System.out.println("usual:  " + Engine.run(counter, new Config(Oracle.usual())).label());
        System.out.println("random: " + sweep(counter, 200, 0.3));
        for (int s = 0; s < 200; s++) {
            Outcome o = Engine.run(counter, new Config(Oracle.random(s, 0.3)));
            if (!o.label().equals("count=6")) {
                Outcome again = Engine.run(counter, new Config(Oracle.replay(o.schedule(), false)));
                System.out.println("seed " + s + ": " + o.label() + ", " + o.schedule().departures().size() + " departures of "
                        + o.choices() + " choices; strict replay: " + again.label());
                Shrinker.Result r = Shrinker.shrink(counter, o.schedule(), x -> !x.label().equals("count=6"));
                System.out.println("shrunk in " + r.runs() + " runs to " + r.outcome().label() + ": " + r.schedule());
                break;
            }
        }

        System.out.println("\n== 2. the store buffer as an agent ==");
        System.out.println("SC,  bound 3: " + new TreeSet<>(Explorer.of(Programs.storeBuffering(Toy::sc, false)).bound(3).reduction(Reduction.NONE).run().outcomes().keySet()));
        SearchResult tso2 = Explorer.of(Programs.storeBuffering(Toy::tso, false)).bound(2).reduction(Reduction.NONE).run();
        System.out.println("TSO, bound 2: " + new TreeSet<>(tso2.outcomes().keySet()) + " in " + tso2.runs() + " runs");
        SearchResult tso = Explorer.of(Programs.storeBuffering(Toy::tso, false)).bound(3).reduction(Reduction.NONE).run();
        System.out.println("TSO, bound 3: " + new TreeSet<>(tso.outcomes().keySet()) + " in " + tso.runs() + " runs");
        System.out.println("TSO, fenced, bound 4: " + new TreeSet<>(Explorer.of(Programs.storeBuffering(Toy::tso, true)).bound(4).reduction(Reduction.NONE).run().outcomes().keySet()));
        System.out.println("TSO usual: " + Engine.run(Programs.storeBuffering(Toy::tso, false), new Config(Oracle.usual())).label());
        System.out.println("\"0 0\" is: " + tso.schedules().get("0 0"));
        System.out.println("TSO random 0.3: " + sweep(Programs.storeBuffering(Toy::tso, false), 1000, 0.3));

        System.out.println("\n== 3. the clock as an agent ==");
        long ms = 1_000_000;
        System.out.println("work 10 ms, timeout 50 ms, usual: " + Engine.run(Programs.leaseTimeout(10 * ms, 50 * ms), new Config(Oracle.usual())).label());
        System.out.println("work 50 ms, timeout 10 ms, usual: " + Engine.run(Programs.leaseTimeout(50 * ms, 10 * ms), new Config(Oracle.usual())).label());
        SearchResult lease = Explorer.of(Programs.leaseTimeout(10 * ms, 12 * ms)).bound(3).reduction(Reduction.NONE).run();
        System.out.println("work 10 ms, timeout 12 ms, bound 3: " + new TreeSet<>(lease.outcomes().keySet()) + " in " + lease.runs() + " runs");
        System.out.println("\"timed out\" is: " + lease.schedules().get("timed out"));
        Outcome spin = Engine.run(Programs.spinForSleeper(5 * ms), new Config(Oracle.usual()));
        System.out.println("spinner and a 5 ms sleeper, usual: " + spin.kind() + " " + spin.label() + " after " + spin.steps() + " steps");

        System.out.println("\n== 4. a script: hold a thread at a site; time passes while it is held ==");
        Hold hold = new Hold("holder", "Pool.release:before");
        Outcome held = Engine.run(Programs.leaseTimeout(10 * ms, 50 * ms), new Config(hold).listening(hold));
        System.out.println("work 10 ms, timeout 50 ms, holder held before its release: " + held.label() + "; " + hold.log);

        reduction();

        System.out.println("\n== 6. cost ==");
        for (int warm = 0; warm < 200; warm++) {
            Engine.run(Programs.parkedAtEnd(4), new Config(Oracle.usual()));
        }
        long t0 = System.nanoTime();
        int n = 2000;
        for (int i = 0; i < n; i++) {
            Engine.run(Programs.parkedAtEnd(4), new Config(Oracle.usual()));
        }
        System.out.printf("a run that ends with 4 threads parked: %.3f ms%n", (System.nanoTime() - t0) / 1e6 / n);
        Body big = Programs.racyCounter(20_000);
        for (double p : new double[] {0, 0.5}) {
            Engine.run(big, new Config(Oracle.random(1, p)));
            t0 = System.nanoTime();
            Outcome o = Engine.run(big, new Config(Oracle.random(2, p)));
            System.out.printf("racy counter 2x20000, switch probability %.1f: %d choices, %.2f us each%n", p, o.choices(),
                    (System.nanoTime() - t0) / 1e3 / o.choices());
        }
    }

    static void reduction() {
        long ms = 1_000_000;
        System.out.println("\n== 5. reduction without a bound: sleep sets against plain search ==");
        int all = Integer.MAX_VALUE;
        for (boolean tsoModel : new boolean[] {false, true}) {
            Programs.MemoryMaker mm = tsoModel ? Toy::tso : Toy::sc;
            long plainRuns = 0, reducedRuns = 0, started = System.nanoTime();
            int mismatched = 0, programs = 0, tooBig = 0;
            for (int seed = 0; seed < 40 && System.nanoTime() - started < 60e9; seed++) {
                Body p = Programs.random(seed, 2, 2, 2, mm);
                SearchResult plain = Explorer.of(p).bound(all).reduction(Reduction.NONE).maxRuns(20_000).run();
                if (!plain.complete()) {
                    tooBig++;
                    continue;
                }
                SearchResult reduced = Explorer.of(p).bound(all).reduction(Reduction.SLEEP_SETS).run();
                plainRuns += plain.runs();
                reducedRuns += reduced.runs();
                programs++;
                mismatched += plain.outcomes().keySet().equals(reduced.outcomes().keySet()) ? 0 : 1;
            }
            System.out.printf("%s, %d programs of 2 threads (%d more too big for plain search): plain %d runs, sleep sets %d (%.1fx),"
                    + " outcome sets differ in %d%n", tsoModel ? "TSO" : "SC", programs, tooBig, plainRuns, reducedRuns,
                    plainRuns / (double) reducedRuns, mismatched);
        }

        System.out.println("\n== 5b. reduction under a bound ==");
        for (boolean tsoModel : new boolean[] {false, true}) {
            Programs.MemoryMaker mm = tsoModel ? Toy::tso : Toy::sc;
            for (int bound = 1; bound <= (tsoModel ? 3 : 4); bound++) {
                long plainRuns = 0, neededRuns = 0, sleepRuns = 0, started = System.nanoTime();
                int neededDiffers = 0, sleepMisses = 0, programs = 0;
                for (int seed = 0; seed < 40 && System.nanoTime() - started < 45e9; seed++) {
                    Body p = Programs.random(seed, 3, 2, 2, mm);
                    SearchResult plain = Explorer.of(p).bound(bound).reduction(Reduction.NONE).run();
                    SearchResult needed = Explorer.of(p).bound(bound).reduction(Reduction.NEEDED_DEPARTURES).run();
                    SearchResult sleep = Explorer.of(p).bound(bound).reduction(Reduction.SLEEP_SETS).maxRuns(all).unchecked().run();
                    plainRuns += plain.runs();
                    neededRuns += needed.runs();
                    sleepRuns += sleep.runs();
                    programs++;
                    if (!needed.outcomes().keySet().equals(plain.outcomes().keySet())) {
                        neededDiffers++;
                        System.out.println("  DIFFERS seed " + seed + ": plain " + plain.outcomes().keySet() + " needed " + needed.outcomes().keySet());
                    }
                    sleepMisses += sleep.outcomes().keySet().containsAll(plain.outcomes().keySet()) ? 0 : 1;
                }
                System.out.printf("%s, bound %d, %d programs of 3 threads: plain %d runs; needed departures %d (%.1fx), outcome sets differ in %d;"
                        + " sleep sets %d (%.1fx), lose an outcome in %d%n", tsoModel ? "TSO" : "SC", bound, programs, plainRuns, neededRuns,
                        plainRuns / (double) neededRuns, neededDiffers, sleepRuns, plainRuns / (double) sleepRuns, sleepMisses);
            }
        }
    }

    /**
     * A one-step script: {@code thread} is held from the moment it is about to step at {@code site}. No support from
     * the engine: holding is not choosing it, and with everything else blocked the clock is what's left to choose.
     */
    static final class Hold implements Oracle, Engine.Listener {
        final String thread, site;
        final java.util.List<String> log = new java.util.ArrayList<>();
        int ticks;

        Hold(String thread, String site) {
            this.thread = thread;
            this.site = site;
        }

        private boolean held(Choice.View v) {
            return v.name().equals(thread) && site.equals(v.site());
        }

        @Override
        public int next(Choice.Next c) {
            for (int i = 0; i < c.size(); i++) {
                if (!held(c.enabled().get(i))) {
                    if (AgentView.of(c.enabled().get(i)).rank() == Engine.Rank.LAZY) {
                        ticks++;
                        String note = "time passed while " + thread + " was held (x" + ticks + ")";
                        if (ticks > 1) {
                            log.set(log.size() - 1, note);
                        } else {
                            log.add(note);
                        }
                    }
                    return i;
                }
            }
            return 0;
        }

        @Override
        public int resolve(Choice.Resolve c) {
            return 0;
        }

        @Override
        public void onStep(Choice.View agent) {
            if (held(agent)) {
                log.add(thread + " stepped at " + site + " (nothing else could)");
            }
        }
    }
}
