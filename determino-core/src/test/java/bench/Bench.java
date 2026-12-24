package bench;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.SearchResult;

/**
 * A small benchmark of the engine and the sandbox: not a test (no assertions), run by hand.
 *
 * <pre>java -cp determino-core/target/classes:determino-core/target/test-classes:determino-engine/target/classes bench.Bench [name...]</pre>
 *
 * Each number is the median of five repeats after one warm-up, in the same JVM. Compare runs on the same machine
 * only; what matters is the ratio before and after a change.
 */
public final class Bench {
    private Bench() {}

    /** A long single-threaded run: N field increments, each a step. */
    public static class Increment {
        static int counter;

        public static void main(String[] a) {
            int n = Integer.parseInt(a[0]);
            for (int i = 0; i < n; i++) counter++;
        }
    }

    /** Many short-lived objects, each with two field reads: the memory model's histories grow with them. */
    public static class Allocate {
        static final class Point { int x, y; Point(int x, int y) { this.x = x; this.y = y; } }
        static long sum;

        public static void main(String[] a) {
            int n = Integer.parseInt(a[0]);
            for (int i = 0; i < n; i++) { Point p = new Point(i, i); sum += p.x + p.y; }
        }
    }

    /** Two threads and a lock: monitors, contention, hand-overs. */
    public static class Contended {
        static final Object LOCK = new Object();
        static int counter;

        public static void main(String[] a) throws Exception {
            int n = Integer.parseInt(a[0]);
            Runnable r = () -> { for (int i = 0; i < n; i++) synchronized (LOCK) { counter++; } };
            Thread t = new Thread(r);
            t.start();
            r.run();
            t.join();
        }
    }

    /** Eight threads on one lock: hand-overs under contention, with more carriers than cores to spare. */
    public static class Contended8 {
        static final Object LOCK = new Object();
        static int counter;

        public static void main(String[] a) throws Exception {
            int n = Integer.parseInt(a[0]);
            Runnable r = () -> { for (int i = 0; i < n; i++) synchronized (LOCK) { counter++; } };
            Thread[] ts = new Thread[8];
            for (int i = 0; i < 8; i++) { ts[i] = new Thread(r); ts[i].start(); }
            for (Thread t : ts) t.join();
        }
    }

    /** A thread that sleeps and wakes: the clock, timers, hand-overs. */
    public static class Sleeper {
        static int wakes;

        public static void main(String[] a) throws Exception {
            int n = Integer.parseInt(a[0]);
            for (int i = 0; i < n; i++) { Thread.sleep(1); wakes++; }
        }
    }

    public static class Counter {
        static int count;

        public static void main(String[] a) throws Exception {
            int times = Integer.parseInt(a[0]);
            Runnable add = () -> { for (int i = 0; i < times; i++) count++; };
            Thread first = new Thread(add);
            Thread second = new Thread(add);
            first.start();
            second.start();
            first.join();
            second.join();
        }
    }

    public static class MessagePassing {
        static int x, f, r1, r2;

        public static void main(String[] a) throws Exception {
            Thread t = new Thread(() -> { int p = f; int q = x; r1 = p; r2 = q; });
            t.start();
            x = 1;
            f = 1;
            t.join();
        }
    }

    public static class Uncaught {
        public static void main(String[] a) {
            throw new IllegalStateException("x");
        }
    }

    private record Case(String name, Supplier<Number> measure) {}

    public static void main(String[] args) {
        List<String> only = List.of(args);
        int warmups = 1, repeats = 5;
        List<Case> cases = new ArrayList<>();
        cases.add(new Case("first run (cold: agent, rewrites)", () -> {
            long t0 = System.nanoTime();
            Scenario.main(Counter.class, "1").run(Oracle.usual());
            return System.nanoTime() - t0;
        }));
        cases.add(new Case("second run (warm)", () -> {
            Scenario s = Scenario.main(Counter.class, "1");
            s.run(Oracle.usual());
            long t0 = System.nanoTime();
            s.run(Oracle.usual());
            return System.nanoTime() - t0;
        }));
        cases.add(new Case("increment 50k: ns/step", () -> nsPerStep(Increment.class, "50000")));
        cases.add(new Case("allocate 20k: ns/step", () -> nsPerStep(Allocate.class, "20000")));
        cases.add(new Case("contended 5k each: ns/step", () -> nsPerStep(Contended.class, "5000")));
        cases.add(new Case("contended8 2k each: ns/step", () -> nsPerStep(Contended8.class, "2000")));
        cases.add(new Case("sleeper 1k: ns/step", () -> nsPerStep(Sleeper.class, "1000")));
        cases.add(new Case("search counter bound 2: us/run", () -> {
            Scenario s = Scenario.main(Counter.class, "2").memoryModel(MemoryModel.X86_64).edition(Edition.E2026_12_TYPICAL);
            SearchResult r = s.search().bound(2).maxRuns(200).run();
            return (double) r.elapsed().toNanos() / 1000 / Math.max(1, r.runs());
        }));
        cases.add(new Case("search counter bound 2, JMM minimal: us/run", () -> {
            Scenario s = Scenario.main(Counter.class, "2").memoryModel(MemoryModel.JMM).edition(Edition.E2026_12_MINIMAL);
            SearchResult r = s.search().bound(2).maxRuns(200).run();
            return (double) r.elapsed().toNanos() / 1000 / Math.max(1, r.runs());
        }));
        cases.add(new Case("search MP bound 2, ARM64 typical: us/run", () -> {
            Scenario s = Scenario.main(MessagePassing.class).memoryModel(MemoryModel.ARM64).edition(Edition.E2026_12_TYPICAL);
            SearchResult r = s.search().bound(2).maxRuns(400).run();
            return (double) r.elapsed().toNanos() / 1000 / Math.max(1, r.runs());
        }));
        cases.add(new Case("uncaught exception: us/run", () -> {
            Scenario s = Scenario.main(Uncaught.class);
            long t0 = System.nanoTime();
            s.run(Oracle.usual());
            return (System.nanoTime() - t0) / 1000.0;
        }));
        cases.add(new Case("retained after 100k-step run: MB", () -> {
            Scenario.main(Allocate.class, "50000").run(Oracle.usual());
            long before = used();
            Scenario.main(Allocate.class, "50000").run(Oracle.usual());
            long after = used();
            return Math.max(0, after - before) / 1048576.0;
        }));
        for (Case c : cases) {
            if (!only.isEmpty() && !only.contains(c.name().split(" ")[0])) continue;
            List<Double> samples = new ArrayList<>();
            for (int i = 0; i < warmups + repeats; i++) {
                double v = c.measure().get().doubleValue();
                if (i >= warmups) samples.add(v);
            }
            samples.sort(Double::compare);
            double median = samples.get(samples.size() / 2);
            System.out.printf(Locale.ROOT, "%-42s %12.2f  (min %.2f, max %.2f)%n", c.name(), median, samples.get(0), samples.get(samples.size() - 1));
        }
    }

    private static double nsPerStep(Class<?> program, String arg) {
        Scenario s = Scenario.main(program, arg);
        Outcome o = s.run(Oracle.usual());
        long t0 = System.nanoTime();
        Outcome again = s.run(Oracle.usual());
        long ns = System.nanoTime() - t0;
        return (double) ns / Math.max(1, again.steps());
    }

    private static long used() {
        for (int i = 0; i < 4; i++) {
            System.gc();
            try { Thread.sleep(50); } catch (InterruptedException e) {}
        }
        Runtime r = Runtime.getRuntime();
        return r.totalMemory() - r.freeMemory();
    }
}
