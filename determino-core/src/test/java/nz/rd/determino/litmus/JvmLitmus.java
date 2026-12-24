package nz.rd.determino.litmus;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicIntegerArray;
import javax.tools.ToolProvider;
import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.SearchResult;

/**
 * Looks for outcomes that this machine's JVM gives and determino doesn't: random small programs ({@link LitmusProgram}), each
 * run millions of times by the JVM itself, and searched by determino under the typical edition.
 *
 * <p>Not finding an outcome shows nothing by itself: the search may have stopped short. So one not found within {@link #BOUND}
 * departures is searched for again without a bound. If that search ends, it has made every run the model has, and the outcome
 * is a {@code GAP} in the model. If it is cut off, the outcome is {@code NOT FOUND}, which says nothing of the model: search on.
 * An outcome that the JMM's axioms forbid ({@link Axioms}, which enumerate every execution) is a bug in the JVM or in them.
 * Not a test: what a machine shows is up to the machine, and it wants cores to itself.
 *
 * <p>{@code -Dlitmus.bound} (5) and {@code -Dlitmus.seconds} for one search (60) make it try harder, overnight say.
 *
 * <p>{@code JvmLitmus [programs] [seed] [milliseconds each] [locks: only programs with a lock]}, on an x86-64 machine: {@code
 * scripts/litmus-on-jvm.sh}. A program with a lock is run a second time on locks that have been waited on (or are otherwise
 * inflated), which HotSpot leaves in another way.
 */
final class JvmLitmus {
    private static final int STATES = 1024;
    private static final int BOUND = Integer.getInteger("litmus.bound", 5);
    /** How long one search may take before it is cut off. */
    private static final Duration SEARCH = Duration.ofSeconds(Integer.getInteger("litmus.seconds", 60));
    /** More departures than any of these programs has steps. */
    private static final int NO_BOUND = 1_000;

    public static void main(String[] args) throws Throwable {
        int count = args.length > 0 ? Integer.parseInt(args[0]) : 50;
        long seed = args.length > 1 ? Long.parseLong(args[1]) : 1;
        long millis = args.length > 2 ? Long.parseLong(args[2]) : 1_000;
        boolean locks = args.length > 3 && args[3].equals("locks");
        MemoryModel cpu = switch (System.getProperty("os.arch")) {
            case "amd64", "x86_64" -> MemoryModel.X86_64;
            case "aarch64" -> MemoryModel.ARM64;
            default -> throw new IllegalStateException("no model of " + System.getProperty("os.arch"));
        };
        Random random = new Random(seed);
        List<LitmusProgram> programs = new ArrayList<>();
        // A store under a lock, then a load, against a store, a fence and a load: known to show whether leaving a lock is a fence.
        programs.add(new LitmusProgram(2, false, List.of(
                List.of(new LitmusProgram.Lock(true), new LitmusProgram.Write(1, LitmusProgram.Mode.PLAIN, 1, -1, -1, 0),
                        new LitmusProgram.Lock(false), new LitmusProgram.Read(0, LitmusProgram.Mode.PLAIN)),
                List.of(new LitmusProgram.Write(0, LitmusProgram.Mode.VOLATILE, 1, -1, -1, 0), new LitmusProgram.Read(1, LitmusProgram.Mode.PLAIN)))));
        while (programs.size() < count) {
            LitmusProgram p = LitmusProgram.random(random);
            if (!locks || p.locks()) {
                programs.add(p);
            }
        }
        Path dir = Files.createTempDirectory("jvm-litmus");
        Path source = dir.resolve("Generated.java");
        Files.writeString(source, LitmusProgram.source("Generated", programs, true));
        if (ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", dir.toString(), source.toString()) != 0) {
            throw new IllegalStateException("doesn't compile: " + source);
        }
        int gaps = 0, notFound = 0, deep = 0, shown = 0, forbidden = 0;
        try (URLClassLoader loader = new URLClassLoader(new URL[] {dir.toUri().toURL()}, null)) {
            Class<?> c = loader.loadClass("Generated");
            for (int i = 0; i < count; i++) {
                LitmusProgram p = programs.get(i);
                Set<String> axioms = Axioms.outcomes(p, MemoryModel.JMM);
                for (boolean waited : p.locks() ? new boolean[] {false, true} : new boolean[] {false}) {
                    Map<String, Long> seen = run(c, "p" + i, p.threads().size(), millis, waited);
                    shown += seen.size();
                    if (i == 0) {
                        System.out.println("p0, a load after a block with a store in it" + (waited ? ", its lock waited on: " : ": ") + seen);
                    }
                    for (MemoryModel m : new MemoryModel[] {cpu, MemoryModel.JMM}) {
                        Set<String> only = new TreeSet<>(seen.keySet());
                        for (int bound = 2; bound <= BOUND && !only.isEmpty(); bound++) {
                            only.removeAll(search(loader, (waited ? "q" : "p") + i, m, bound).outcomes().keySet());
                        }
                        String verdict = null;
                        if (!only.isEmpty()) {
                            Set<String> late = new TreeSet<>(only);
                            SearchResult all = search(loader, (waited ? "q" : "p") + i, m, NO_BOUND);
                            only.removeAll(all.outcomes().keySet());
                            late.removeAll(only);
                            if (!late.isEmpty()) {
                                deep++;
                                System.out.println("DEEP p" + i + ": " + m + " gives " + late + ", but not within bound " + BOUND);
                            }
                            verdict = all.complete() ? "GAP" : "NOT FOUND";
                        }
                        Set<String> wrong = new TreeSet<>(only);
                        wrong.removeAll(axioms);
                        if (!only.isEmpty()) {
                            boolean gap = verdict.equals("GAP");
                            gaps += gap ? 1 : 0;
                            notFound += gap ? 0 : 1;
                            System.out.println(verdict + " p" + i + (waited ? " (lock waited on)" : "") + ": " + m
                                    + (gap ? " doesn't give " : ", in a search cut off before its end, hasn't given ") + only
                                    + (wrong.isEmpty() ? "" : ", AND THE JMM FORBIDS " + wrong) + "; the JVM gave " + seen + "\n" + p.java("p" + i, waited));
                        }
                        forbidden += m == cpu ? wrong.size() : 0;
                    }
                }
                if (i % 10 == 9) {
                    System.out.println("... " + (i + 1) + " programs");
                }
            }
        }
        System.out.println("JVM LITMUS seed " + seed + ": " + count + " programs, " + shown + " outcomes shown by the JVM, " + gaps + " gaps, "
                + notFound + " not found by a search cut off, " + deep + " deeper than bound " + BOUND + ", "
                + forbidden + " outcomes the JMM forbids");
        System.exit(gaps == 0 && forbidden == 0 ? 0 : 1);
    }

    private static SearchResult search(ClassLoader loader, String method, MemoryModel m, int bound) {
        return Scenario.of(loader, "Generated", method).edition(Edition.E2026_12_TYPICAL).memoryModel(m).search().bound(bound)
                .maxTime(SEARCH).threads(Runtime.getRuntime().availableProcessors()).run();
    }

    /** How often the JVM gives each outcome in {@code millis}, half the time with the threads kept together state by state. */
    private static Map<String, Long> run(Class<?> c, String name, int threads, long millis, boolean inflate) throws Throwable {
        MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        MethodHandle state = lookup.findStatic(c, "state", MethodType.methodType(Object.class));
        MethodHandle outcome = lookup.findStatic(c, name + "_outcome", MethodType.methodType(String.class, Object.class));
        Map<String, Long> seen = new TreeMap<>();
        Object[][] states = {new Object[STATES]};
        fill(states[0], state, inflate);
        AtomicIntegerArray turns = new AtomicIntegerArray(16 * threads);
        long end = System.nanoTime() + millis * 1_000_000;
        int[] round = {0};
        Throwable[] failed = {null};
        CyclicBarrier barrier = new CyclicBarrier(threads, () -> {
            try {
                if (round[0] > 0) {
                    for (Object s : states[0]) {
                        seen.merge((String) outcome.invokeExact(s), 1L, Long::sum);
                    }
                    fill(states[0], state, inflate);
                }
                round[0] = System.nanoTime() > end ? -1 : round[0] + 1;
            } catch (Throwable t) {
                failed[0] = t;
                round[0] = -1;
            }
        });
        List<Thread> all = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            MethodHandle actor = lookup.findStatic(c, name + "_t" + t,
                    MethodType.methodType(void.class, Object[].class, AtomicIntegerArray.class, int.class));
            Thread thread = new Thread(() -> {
                try {
                    while (true) {
                        barrier.await();
                        if (round[0] < 0) {
                            return;
                        }
                        actor.invoke(states[0], round[0] % 2 == 0 ? turns : null, round[0] * STATES);
                    }
                } catch (Throwable e) {
                    failed[0] = e;
                    barrier.reset();
                }
            });
            all.add(thread);
            thread.start();
        }
        for (Thread t : all) {
            t.join();
        }
        if (failed[0] != null) {
            throw new IllegalStateException(name, failed[0]);
        }
        return seen;
    }

    /** New states each time: an object made again where another was is as likely to share a cache line, or not, as in a program. */
    private static void fill(Object[] states, MethodHandle make, boolean inflate) throws Throwable {
        for (int i = 0; i < states.length; i++) {
            Object s = (Object) make.invokeExact();
            if (inflate) {
                synchronized (s) {
                    System.identityHashCode(s); // There is no room for it beside a lock's address: HotSpot makes a monitor.
                }
            }
            states[i] = s;
        }
    }

    private JvmLitmus() {}
}
