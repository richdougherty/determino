package nz.rd.determino;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.TreeSet;
import nz.rd.determino.internal.sandbox.Machine;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;

/**
 * {@code ReductionCampaign} for the layer its toys don't have: random compiled programs under the memory models
 * that decide what reads return (the JMM, ARM, each with and without load buffering) and under TSO as the Java
 * layer has it. Needed departures against plain search at each bound; a lost outcome here is a step of
 * {@link Machine} or a model that didn't say what it touches.
 *
 * <p>Programs are generated as Java source (threads of a few statements over two plain fields and a volatile one:
 * plain, volatile, acquire and release accesses, a store of what was read, a store under a branch, fences, a
 * compare-and-set, a monitor, a short spin), compiled once, and each run as a {@link Scenario}.
 *
 * <p>A {@code main}: {@code java -cp target/classes:target/test-classes:... nz.rd.determino.ModelCampaign [programs] [maxBound] [models] [shapes] [firstSeed] [maxPlainRuns]},
 * {@code models} a comma-separated list of {@code tso,jmm,jmmdeps,arm,jmmlb,armlb} or {@code all}; {@code -Dbusy=true} for
 * time passing while something could run.
 */
final class ModelCampaign {
    private ModelCampaign() {}

    private record Shape(String name, int threads, int length, int[] kinds) {}

    private static final int READ = 0, WRITE = 1, COPY = 2, VREAD = 3, VWRITE = 4, BRANCH = 5, FENCE = 6, ACQUIRE = 7, RELEASE = 8, SPIN = 9, LOCKED = 10, CAS = 11;

    private static final Shape[] SHAPES = {
        new Shape("plain", 3, 2, new int[] {READ, READ, WRITE, WRITE, COPY, BRANCH}),
        new Shape("plain, two threads", 2, 3, new int[] {READ, READ, WRITE, WRITE, COPY, BRANCH}),
        new Shape("ordered", 3, 2, new int[] {READ, WRITE, VREAD, VWRITE, ACQUIRE, RELEASE, FENCE}),
        new Shape("ordered, two threads", 2, 3, new int[] {READ, WRITE, WRITE, VREAD, VWRITE, ACQUIRE, RELEASE, FENCE, CAS}),
        new Shape("writers and a reader", 3, 2, new int[] {WRITE, WRITE, WRITE, VWRITE, VREAD, ACQUIRE, READ, SPIN}),
        new Shape("locks and spins", 3, 2, new int[] {READ, WRITE, COPY, LOCKED, LOCKED, SPIN, CAS}),
        new Shape("four threads", 4, 1, new int[] {READ, WRITE, COPY, VREAD, VWRITE, ACQUIRE, RELEASE, BRANCH, CAS}),
    };

    private static String statement(SplittableRandom r, int kind) {
        String loc = r.nextBoolean() ? "x" : "y", reg = r.nextBoolean() ? "r" : "q";
        int k = 1 + r.nextInt(2);
        return switch (kind) {
            case READ -> reg + " = s." + loc + ";";
            case WRITE -> "s." + loc + " = " + k + ";";
            case COPY -> "s." + loc + " = " + reg + " + 1;";
            case VREAD -> reg + " = s.v;";
            case VWRITE -> "s.v = " + k + ";";
            case BRANCH -> "if (" + reg + " == 1) s." + loc + " = " + k + ";";
            case FENCE -> "VarHandle." + new String[] {"fullFence", "acquireFence", "releaseFence", "loadLoadFence", "storeStoreFence"}[r.nextInt(5)] + "();";
            case ACQUIRE -> reg + " = (int) " + loc.toUpperCase() + ".getAcquire(s);";
            case RELEASE -> loc.toUpperCase() + ".setRelease(s, " + k + ");";
            case SPIN -> "for (int i = 0; i < 2 && s." + loc + " != " + k + "; i++) Thread.onSpinWait();";
            case LOCKED -> r.nextBoolean() ? "synchronized (s) { s." + loc + " = " + reg + " + 1; }" : "synchronized (s) { " + reg + " = s." + loc + "; }";
            default -> reg + " = " + loc.toUpperCase() + ".compareAndSet(s, 0, " + k + ") ? 1 : 0;";
        };
    }

    private static List<List<String>> code(long seed, Shape s) {
        SplittableRandom r = new SplittableRandom(seed);
        List<List<String>> code = new ArrayList<>();
        for (int t = 0; t < s.threads(); t++) {
            List<String> statements = new ArrayList<>();
            for (int i = 0; i < s.length(); i++) {
                statements.add(statement(r, s.kinds()[r.nextInt(s.kinds().length)]));
            }
            code.add(statements);
        }
        return code;
    }

    private static String source(String name, List<List<String>> code) {
        StringBuilder sb = new StringBuilder("package gen;\nimport java.lang.invoke.MethodHandles;\nimport java.lang.invoke.VarHandle;\npublic final class " + name + " {\n"
                + "  static final class S { int x; int y; volatile int v; int r0, q0, r1, q1, r2, q2, r3, q3; }\n"
                + "  static final VarHandle X, Y;\n  static {\n    try {\n      X = MethodHandles.lookup().findVarHandle(S.class, \"x\", int.class);\n"
                + "      Y = MethodHandles.lookup().findVarHandle(S.class, \"y\", int.class);\n    } catch (ReflectiveOperationException e) {\n"
                + "      throw new ExceptionInInitializerError(e);\n    }\n  }\n  public static String race() throws InterruptedException {\n    S s = new S();\n");
        for (int t = 0; t < code.size(); t++) {
            sb.append("    Thread t").append(t).append(" = new Thread(() -> {\n      int r = 0, q = 0;\n");
            for (String statement : code.get(t)) {
                sb.append("      ").append(statement).append('\n');
            }
            sb.append("      s.r").append(t).append(" = r;\n      s.q").append(t).append(" = q;\n    }, \"T").append(t).append("\");\n");
        }
        for (int t = 0; t < code.size(); t++) {
            sb.append("    t").append(t).append(".start();\n");
        }
        for (int t = 0; t < code.size(); t++) {
            sb.append("    t").append(t).append(".join();\n");
        }
        sb.append("    return \"\"");
        for (int t = 0; t < code.size(); t++) {
            sb.append(" + s.r").append(t).append(" + s.q").append(t).append(" + \" \"");
        }
        return sb.append(" + \"| \" + s.x + s.y + s.v;\n  }\n}\n").toString();
    }

    private static Scenario under(Scenario s, String model) {
        Scenario m = switch (model) {
            case "tso" -> s.memoryModel(MemoryModel.X86_64);
            case "jmm" -> s.memoryModel(MemoryModel.JMM).dependencyOrdering(false); // The letter, not 2026-12-typical's.
            case "jmmdeps" -> s.memoryModel(MemoryModel.JMM).dependencyOrdering();
            case "arm" -> s.memoryModel(MemoryModel.ARM64);
            case "jmmlb" -> s.memoryModel(MemoryModel.JMM).dependencyOrdering(false).loadBuffering();
            case "armlb" -> s.memoryModel(MemoryModel.ARM64).loadBuffering();
            default -> throw new IllegalArgumentException(model);
        };
        return Boolean.getBoolean("busy") ? m.busyTime() : m;
    }

    public static void main(String[] args) throws Exception {
        int programs = args.length > 0 ? Integer.parseInt(args[0]) : 40;
        int maxBound = args.length > 1 ? Integer.parseInt(args[1]) : 2;
        String[] models = (args.length > 2 && !args[2].equals("all") ? args[2] : "tso,jmm,jmmdeps,arm,jmmlb,armlb").split(",");
        String only = args.length > 3 ? args[3] : "";
        int first = args.length > 4 ? Integer.parseInt(args[4]) : 0;
        int cap = args.length > 5 ? Integer.parseInt(args[5]) : 20_000;

        Path dir = Files.createTempDirectory("model-campaign");
        Path src = Files.createDirectories(dir.resolve("src/gen"));
        List<String> files = new ArrayList<>();
        List<List<List<List<String>>>> code = new ArrayList<>();
        for (int sh = 0; sh < SHAPES.length; sh++) {
            code.add(new ArrayList<>());
            for (int p = 0; p < programs; p++) {
                List<List<String>> c = code(first + p, SHAPES[sh]);
                code.get(sh).add(c);
                Path f = src.resolve("P" + sh + "_" + p + ".java");
                Files.writeString(f, source("P" + sh + "_" + p, c));
                files.add(f.toString());
            }
        }
        List<String> javac = new ArrayList<>(List.of("-d", dir.resolve("classes").toString(), "-nowarn"));
        javac.addAll(files);
        if (javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, javac.toArray(new String[0])) != 0) {
            throw new IllegalStateException("the generated programs don't compile");
        }
        ClassLoader loader = new java.net.URLClassLoader(new java.net.URL[] {dir.resolve("classes").toUri().toURL()}, ModelCampaign.class.getClassLoader());

        System.out.println("time: " + (Boolean.getBoolean("busy") ? "may pass while something could run" : "passes only when nothing can step") + "; seeds from " + first);
        int programBounds = 0, losing = 0;
        for (String model : models) {
            for (int sh = 0; sh < SHAPES.length; sh++) {
                Shape shape = SHAPES[sh];
                if (!only.isEmpty() && !only.equals("all") && !shape.name().startsWith(only)) {
                    continue;
                }
                for (int bound = 1; bound <= maxBound; bound++) {
                    long plainRuns = 0, runs = 0;
                    int done = 0, tooBig = 0, lost = 0, extra = 0, shown = 0;
                    for (int p = 0; p < programs; p++) {
                        Scenario s = under(Scenario.of(loader, "gen.P" + sh + "_" + p, "race"), model);
                        SearchResult plain = s.explore(bound, Reduction.NONE, cap);
                        if (!plain.complete()) {
                            tooBig++;
                            continue;
                        }
                        SearchResult needed = s.explore(bound, Reduction.NEEDED_DEPARTURES, Integer.MAX_VALUE);
                        done++;
                        plainRuns += plain.runs();
                        runs += needed.runs();
                        TreeSet<String> missing = new TreeSet<>(plain.outcomes().keySet());
                        missing.removeAll(needed.outcomes().keySet());
                        if (!missing.isEmpty()) {
                            lost++;
                            if (shown++ < 3) {
                                System.out.println("  LOST " + model + ", " + shape.name() + ", bound " + bound + ", seed " + (first + p));
                                for (List<String> t : code.get(sh).get(p)) {
                                    System.out.println("    " + String.join(" ", t));
                                }
                                for (String o : missing) {
                                    System.out.println("    " + o + " by " + plain.schedules().get(o));
                                }
                            }
                        }
                        extra += plain.outcomes().keySet().containsAll(needed.outcomes().keySet()) ? 0 : 1;
                    }
                    programBounds += done;
                    losing += lost;
                    System.out.println(String.format("%s: %s (%d threads x %d), bound %d: %d programs (%d too big), plain %d runs; needed departures %d (%.1fx) loses in %d, adds in %d",
                            model, shape.name(), shape.threads(), shape.length(), bound, done, tooBig, plainRuns, runs, plainRuns / (double) Math.max(1, runs), lost, extra));
                }
            }
        }
        System.out.println("in all: " + programBounds + " program-bounds, " + losing + " lose an outcome");
        System.exit(0);
    }
}
