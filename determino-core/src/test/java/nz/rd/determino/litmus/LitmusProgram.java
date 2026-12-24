package nz.rd.determino.litmus;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Predicate;

/**
 * A small concurrent program: two or three threads of plain, opaque, release/acquire and volatile accesses, atomic
 * swaps and compare-and-sets, fences, one lock, and objects published through one reference and read through it, with
 * data, control and address dependencies, as data. {@link #java} writes it as Java, for determino to run; {@link Axioms}
 * says which outcomes each memory model allows. An outcome is what each read returned, thread by thread, then the
 * locations' last values.
 */
record LitmusProgram(int locations, boolean finals, List<List<Op>> threads) {
    static final String LOCATIONS = "xyz";

    enum Mode { PLAIN, OPAQUE, ACQUIRE, RELEASE, VOLATILE }

    enum Fence { ACQUIRE, RELEASE, FULL, LOAD_LOAD, STORE_STORE }

    sealed interface Op {}

    record Read(int loc, Mode mode) implements Op {}

    /**
     * Stores {@code constant}, or with {@code data >= 0} what the thread's read number {@code data} returned; with
     * {@code guard >= 0} only if that read returned {@code guardValue}.
     */
    record Write(int loc, Mode mode, int constant, int data, int guard, int guardValue) implements Op {}

    record FenceOp(Fence fence) implements Op {}

    /**
     * {@code getAndSet} ({@code expected} -1) or {@code compareAndExchange}, in one of the modes the JDK has: acquire,
     * release or volatile. What it read counts among its thread's reads.
     */
    record Swap(int loc, Mode mode, int expected, int constant) implements Op {}

    /** Enters or leaves the program's one lock. */
    record Lock(boolean enter) implements Op {}

    /** Makes an object whose field (final, if {@link #finals}) is {@code constant}, and stores it in the program's one reference. */
    record Publish(Mode mode, int constant) implements Op {}

    /** Loads the reference, and through it the field: -1 for null. */
    record Through(Mode mode) implements Op {}

    static boolean returns(Op o) {
        return o instanceof Read || o instanceof Swap || o instanceof Through;
    }

    int reads() {
        return (int) threads.stream().flatMap(List::stream).filter(LitmusProgram::returns).count();
    }

    /** Whether some store writes what a read returned: load buffering promises only constants, so may miss it. */
    boolean copies() {
        return threads.stream().flatMap(List::stream).anyMatch(o -> o instanceof Write w && w.data() >= 0);
    }

    /** How a program uses a location: any mode at each access; a volatile field, or plain and opaque reads of one written so. */
    private enum Style { ANY, VOLATILE, COHERENCE }

    /**
     * A program with something to see: every location is written, and touched by more than one thread. Some have a location
     * alone, where what matters is the order of one thread's reads.
     */
    static LitmusProgram random(Random r) {
        return r.nextInt(4) == 0 ? shaped(r) : loose(r);
    }

    /**
     * Shapes that tell one ordering from another, which accesses drawn one by one rarely fall into: a thread a string, a
     * capital a write of the location, else a read. {@code v} is volatile in half of them.
     */
    private static final String[] SHAPES = {
        "Xv|Vx", "Xy|Yx", "XV|vx", "xV|vX", "XV|VX", "XV|vV|vx", "XV|V|vx", "XV|V|vvx", "XV|vY|yx", "X|xV|vx", "X|Y|xy|yx",
        "XX|xxx", "XXX|xxx", "X|X|xxx", "X|X|xx|xx"
    };

    /** One of {@link #SHAPES}, with modes, fences and swaps drawn. */
    private static LitmusProgram shaped(Random r) {
        String shape = SHAPES[r.nextInt(SHAPES.length)];
        String letters = shape.toLowerCase(java.util.Locale.ROOT).replace("|", "");
        List<Character> names = new ArrayList<>(new java.util.TreeSet<>(letters.chars().mapToObj(c -> (char) c).toList()));
        Style[] styles = new Style[names.size()];
        for (int l = 0; l < styles.length; l++) {
            styles[l] = names.size() == 1 ? Style.COHERENCE : names.get(l) == 'v' && r.nextBoolean() ? Style.VOLATILE : Style.ANY;
        }
        int[] written = new int[names.size()];
        List<List<Op>> all = new ArrayList<>();
        for (String thread : shape.split("\\|")) {
            List<Op> ops = new ArrayList<>();
            for (char c : thread.toCharArray()) {
                if (!ops.isEmpty() && r.nextInt(5) == 0) {
                    ops.add(new FenceOp(Fence.values()[r.nextInt(Fence.values().length)]));
                }
                int loc = names.indexOf(Character.toLowerCase(c));
                if (Character.isLowerCase(c)) {
                    ops.add(new Read(loc, mode(r, Mode.ACQUIRE, styles[loc])));
                } else if (r.nextInt(8) == 0) {
                    ops.add(new Swap(loc, new Mode[] {Mode.ACQUIRE, Mode.RELEASE, Mode.VOLATILE}[r.nextInt(3)], -1, ++written[loc]));
                } else {
                    ops.add(new Write(loc, mode(r, Mode.RELEASE, styles[loc]), ++written[loc], -1, -1, 0));
                }
            }
            all.add(ops);
        }
        return new LitmusProgram(names.size(), false, all);
    }

    private static LitmusProgram loose(Random r) {
        while (true) {
            boolean atomics = r.nextInt(3) == 0, locks = r.nextInt(5) == 0, objects = r.nextInt(3) == 0;
            int threads = r.nextInt(4) == 0 ? 3 : 2;
            int locations = r.nextInt(8) == 0 ? 1 : threads == 3 && r.nextInt(3) == 0 ? 3 : 2;
            Style[] styles = new Style[locations];
            for (int l = 0; l < locations; l++) {
                styles[l] = locations == 1 ? Style.COHERENCE : r.nextInt(4) == 0 ? Style.VOLATILE : Style.ANY;
            }
            List<List<Op>> all = new ArrayList<>();
            int[] written = new int[locations];
            int accesses = 0, published = 0;
            for (int t = 0; t < threads; t++) {
                List<Op> ops = new ArrayList<>();
                int n = threads == 3 ? 1 + r.nextInt(2) : 2 + r.nextInt(2);
                int reads = 0;
                for (int i = 0; i < n; i++) {
                    if (i > 0 && r.nextInt(3) == 0) {
                        ops.add(new FenceOp(Fence.values()[r.nextInt(Fence.values().length)]));
                    }
                    int loc = r.nextInt(locations);
                    if (objects && r.nextInt(2) == 0) {
                        if (r.nextBoolean()) {
                            ops.add(new Through(mode(r, Mode.ACQUIRE)));
                            reads++;
                        } else {
                            ops.add(new Publish(mode(r, Mode.RELEASE), ++published));
                        }
                        accesses++; // Two each.
                    } else if (atomics && r.nextInt(3) == 0) {
                        // Now and then a value that may be there already: a write all the same.
                        int constant = r.nextInt(3) == 0 ? r.nextInt(written[loc] + 1) : ++written[loc];
                        ops.add(new Swap(loc, new Mode[] {Mode.ACQUIRE, Mode.RELEASE, Mode.VOLATILE}[r.nextInt(3)], r.nextInt(3) - 1, constant));
                        reads++;
                    } else if (r.nextBoolean()) {
                        ops.add(new Read(loc, mode(r, Mode.ACQUIRE, styles[loc])));
                        reads++;
                    } else {
                        int dep = reads > 0 && r.nextInt(2) == 0 ? r.nextInt(reads) : -1;
                        boolean control = dep >= 0 && r.nextBoolean();
                        ops.add(new Write(loc, mode(r, Mode.RELEASE, styles[loc]), ++written[loc], control ? -1 : dep, control ? dep : -1, control ? 1 : 0));
                    }
                    accesses++;
                }
                if (locks && r.nextInt(4) > 0) {
                    int from = r.nextInt(ops.size()), to = from + 1 + r.nextInt(ops.size() - from);
                    ops.add(to, new Lock(false));
                    ops.add(from, new Lock(true));
                }
                all.add(ops);
            }
            LitmusProgram p = new LitmusProgram(locations, r.nextInt(3) == 0, all);
            if (accesses <= 6 - (locks ? 1 : 0) && p.reads() > 0 && published < 3 && p.interesting()) {
                return p;
            }
        }
    }

    private static Mode mode(Random r, Mode ordered, Style style) {
        return switch (style) {
            case ANY -> mode(r, ordered);
            case VOLATILE -> Mode.VOLATILE;
            case COHERENCE -> r.nextBoolean() ? Mode.PLAIN : Mode.OPAQUE;
        };
    }

    private static Mode mode(Random r, Mode ordered) {
        return switch (r.nextInt(8)) {
            case 0 -> Mode.VOLATILE;
            case 1 -> ordered;
            case 2 -> Mode.OPAQUE;
            default -> Mode.PLAIN;
        };
    }

    /** Whether each location, and the reference if it is used, is written, and used by two threads or more. */
    private boolean interesting() {
        for (int l = 0; l < locations; l++) {
            int loc = l;
            if (!shared(o -> o instanceof Read r && r.loc() == loc, o -> o instanceof Write w && w.loc() == loc || o instanceof Swap x && x.loc() == loc)) {
                return false;
            }
        }
        return threads.stream().flatMap(List::stream).noneMatch(o -> o instanceof Through || o instanceof Publish)
                || shared(o -> o instanceof Through, o -> o instanceof Publish);
    }

    private boolean shared(Predicate<Op> reads, Predicate<Op> writes) {
        return threads.stream().filter(t -> t.stream().anyMatch(reads.or(writes))).count() > 1
                && threads.stream().flatMap(List::stream).anyMatch(writes);
    }

    /** Each thread's code, on the state {@code s}; {@code outcome} gets what the program returns. */
    private List<String> bodies(StringBuilder outcome) {
        List<String> bodies = new ArrayList<>();
        int result = 0;
        for (int t = 0; t < threads.size(); t++) {
            StringBuilder b = new StringBuilder();
            int reads = 0;
            boolean locks = threads.get(t).stream().anyMatch(o -> o instanceof Lock);
            for (int i = 0; locks && i < threads.get(t).stream().filter(LitmusProgram::returns).count(); i++) {
                b.append("      int r").append(i).append(";\n"); // Read inside the lock, used after.
            }
            for (Op o : threads.get(t)) {
                b.append("      ");
                switch (o) {
                    case Read r -> {
                        String f = "s." + LOCATIONS.charAt(r.loc());
                        b.append(locks ? "r" : "int r").append(reads).append(" = ").append(r.mode() == Mode.PLAIN ? f
                                : "(int) " + handle(r.loc()) + ".get" + suffix(r.mode()) + "(s)").append("; s.o").append(result).append(" = r").append(reads).append(";");
                        outcome.append("s.o").append(result).append(" + \" \" + ");
                        result++;
                        reads++;
                    }
                    case Write w -> {
                        String v = w.data() >= 0 ? "r" + w.data() : "" + w.constant();
                        if (w.guard() >= 0) {
                            b.append("if (r").append(w.guard()).append(" == ").append(w.guardValue()).append(") ");
                        }
                        b.append(w.mode() == Mode.PLAIN ? "s." + LOCATIONS.charAt(w.loc()) + " = " + v
                                : handle(w.loc()) + ".set" + suffix(w.mode()) + "(s, " + v + ")").append(";");
                    }
                    case Swap x -> {
                        b.append(locks ? "r" : "int r").append(reads).append(" = (int) ").append(handle(x.loc()))
                                .append(x.expected() < 0 ? ".getAndSet" : ".compareAndExchange").append(x.mode() == Mode.VOLATILE ? "" : suffix(x.mode())).append("(s, ")
                                .append(x.expected() < 0 ? "" : x.expected() + ", ").append(x.constant()).append("); s.o").append(result).append(" = r").append(reads).append(";");
                        outcome.append("s.o").append(result).append(" + \" \" + ");
                        result++;
                        reads++;
                    }
                    case Publish x -> {
                        String ref = finals ? "f" : "n", made = "new " + (finals ? "F" : "N") + "(" + x.constant() + ")";
                        b.append(x.mode() == Mode.PLAIN ? "s." + ref + " = " + made
                                : ref.toUpperCase() + "_.set" + suffix(x.mode()) + "(s, " + made + ")").append(";");
                    }
                    case Through x -> {
                        String type = finals ? "F" : "N", ref = finals ? "f" : "n";
                        b.append(type).append(" n").append(reads).append(" = ").append(x.mode() == Mode.PLAIN ? "s." + ref
                                : "(" + type + ") " + type + "_.get" + suffix(x.mode()) + "(s)").append("; ").append(locks ? "" : "int ").append("r").append(reads)
                                .append(" = n").append(reads).append(" == null ? -1 : n").append(reads).append(".v; s.o").append(result).append(" = r").append(reads).append(";");
                        outcome.append("s.o").append(result).append(" + \" \" + ");
                        result++;
                        reads++;
                    }
                    case Lock l -> b.append(l.enter() ? "synchronized (s) {" : "}");
                    case FenceOp f -> b.append("VarHandle.").append(switch (f.fence()) {
                        case ACQUIRE -> "acquireFence";
                        case RELEASE -> "releaseFence";
                        case FULL -> "fullFence";
                        case LOAD_LOAD -> "loadLoadFence";
                        case STORE_STORE -> "storeStoreFence";
                    }).append("();");
                }
                b.append('\n');
            }
            bodies.add(b.toString());
        }
        for (int l = 0; l < locations; l++) {
            outcome.append(l > 0 ? " + \" \" + " : "").append("s.").append(LOCATIONS.charAt(l));
        }
        return bodies;
    }

    /** A static method {@code name} that runs the program and returns its outcome. */
    String java(String name) {
        return java(name, false);
    }

    /** As {@link #java(String)}, where a thread has waited on the lock before if {@code waited}. */
    String java(String name, boolean waited) {
        StringBuilder b = new StringBuilder("  public static String " + name + "() throws InterruptedException {\n    S s = new S();\n");
        if (waited) {
            b.append("    synchronized (s) { s.wait(1); }\n");
        }
        StringBuilder outcome = new StringBuilder();
        List<String> bodies = bodies(outcome);
        for (int t = 0; t < bodies.size(); t++) {
            b.append("    Thread t").append(t).append(" = new Thread(() -> {\n").append(bodies.get(t)).append("    });\n");
        }
        for (String call : new String[] {"start", "join"}) {
            b.append("   ");
            for (int t = 0; t < threads.size(); t++) {
                b.append(" t").append(t).append('.').append(call).append("();");
            }
            b.append('\n');
        }
        return b.append("    return ").append(outcome).append(";\n  }\n").toString();
    }

    /**
     * The program for a JVM itself to run many times over: a static method {@code name_t0} and so on for each thread, which
     * goes through an array of states, together with the others at each one if {@code turns} isn't null (each says there which
     * it has come to); and {@code name_outcome}.
     */
    String actors(String name) {
        StringBuilder b = new StringBuilder(), outcome = new StringBuilder();
        List<String> bodies = bodies(outcome);
        for (int t = 0; t < bodies.size(); t++) {
            b.append("  static void ").append(name).append("_t").append(t).append("_one(S s) {\n").append(bodies.get(t)).append("  }\n");
            b.append("  public static void ").append(name).append("_t").append(t)
                    .append("(Object[] states, java.util.concurrent.atomic.AtomicIntegerArray turns, int from) {\n")
                    .append("    for (int i = 0; i < states.length; i++) {\n      if (turns != null) {\n        turns.set(").append(16 * t).append(", from + i);\n");
            for (int o = 0; o < bodies.size(); o++) {
                if (o != t) {
                    b.append("        while (turns.get(").append(16 * o).append(") - from - i < 0) Thread.onSpinWait();\n");
                }
            }
            b.append("      }\n      ").append(name).append("_t").append(t).append("_one((S) states[i]);\n    }\n  }\n");
        }
        return b.append("  public static String ").append(name).append("_outcome(Object state) {\n    S s = (S) state;\n    return ").append(outcome).append(";\n  }\n").toString();
    }

    boolean locks() {
        return threads.stream().flatMap(List::stream).anyMatch(o -> o instanceof Lock);
    }

    /** The class around {@link #java}'s methods. */
    static String source(String className, List<LitmusProgram> programs) {
        return source(className, programs, false);
    }

    /** With {@code forJvm}, {@link #actors} of each program too, and {@code q0} and so on: the programs whose lock was waited on. */
    static String source(String className, List<LitmusProgram> programs, boolean forJvm) {
        StringBuilder b = new StringBuilder("import java.lang.invoke.*;\npublic class " + className + " {\n"
                + "  static final class N { int v; N(int v) { this.v = v; } }\n  static final class F { final int v; F(int v) { this.v = v; } }\n"
                + "  static final class S { int x, y, z, o0, o1, o2, o3, o4, o5; N n; F f; }\n  static final VarHandle X, Y, Z, N_, F_;\n"
                + "  static {\n    try {\n      MethodHandles.Lookup l = MethodHandles.lookup();\n");
        for (int l = 0; l < 3; l++) {
            b.append("      ").append(handle(l)).append(" = l.findVarHandle(S.class, \"").append(LOCATIONS.charAt(l)).append("\", int.class);\n");
        }
        b.append("      N_ = l.findVarHandle(S.class, \"n\", N.class);\n      F_ = l.findVarHandle(S.class, \"f\", F.class);\n");
        b.append("    } catch (ReflectiveOperationException e) { throw new ExceptionInInitializerError(e); }\n  }\n");
        if (forJvm) {
            b.append("  public static Object state() { return new S(); }\n");
        }
        for (int i = 0; i < programs.size(); i++) {
            b.append(programs.get(i).java("p" + i));
            if (forJvm) {
                b.append(programs.get(i).java("q" + i, true)).append(programs.get(i).actors("p" + i));
            }
        }
        return b.append("}\n").toString();
    }

    private static String handle(int loc) {
        return "" + Character.toUpperCase(LOCATIONS.charAt(loc));
    }

    private static String suffix(Mode m) {
        return switch (m) {
            case PLAIN -> "";
            case OPAQUE -> "Opaque";
            case ACQUIRE -> "Acquire";
            case RELEASE -> "Release";
            case VOLATILE -> "Volatile";
        };
    }
}
