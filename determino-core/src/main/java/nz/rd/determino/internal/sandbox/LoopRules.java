package nz.rd.determino.internal.sandbox;

import java.util.List;
import nz.rd.determino.internal.scope.Scope;
import nz.rd.determino.internal.scope.ScopeKey;
import nz.rd.determino.internal.scope.ScopeTable;

/**
 * What a scenario says about its loops, over what spin detection makes of them: loops that are spins whatever they
 * seem to do ({@code Sandbox.spinLoop}), loops that are work ({@code Sandbox.workingLoop}), loops where detection is
 * aggressive ({@code Sandbox.aggressiveSpins}), and whether a loop with no hint is ever taken for a spin at all
 * ({@code Sandbox.spinHeuristic}).
 *
 * <p>A rule names loops as {@code pkg.Class#method[n]} (the method's nth loop, counting from 1 in bytecode order: the
 * order of the loops' first instructions, stable when lines move), {@code pkg.Class#method:line} (the loop whose head
 * is on that line), {@code pkg.Class#method} (every loop in the method, every overload), {@code pkg.Class#*} (every
 * loop in the class) or {@code pkg.*} (every loop in the package's classes, nested ones included; not its
 * subpackages'): the class by its binary name ({@code pkg.Outer$Inner}), as the program knows it, a JDK class brought
 * inside too. Where several spin and working rules name a loop, the one that names it most closely wins; between a spin
 * and a working rule that name it as closely, work. An aggressive rule applies only where no spin or working rule names
 * the loop.
 *
 * @param spins rules for loops that are spins
 * @param working rules for loops that are work
 * @param aggressive rules for loops whose turns are spins as long as nothing they change has been read by another
 *     thread since the loop began
 * @param heuristic false: only a loop a rule calls a spin (or aggressive), or one with a spin hint or a yield, ever
 *     stands aside
 */
public record LoopRules(List<String> spins, List<String> working, List<String> aggressive, boolean heuristic) {
    /**
     * A loop is a spin (true) or work (false) whatever it seems to do. Two rules as close that disagree are a tie, which
     * no rule decides: {@link Tie}.
     */
    static final ScopeKey<Boolean> SPIN = ScopeKey.of("spin", (a, b) -> {
        if (!a.equals(b)) {
            throw new Tie();
        }
        return a;
    });
    /** A loop's detection is aggressive. */
    static final ScopeKey<Boolean> AGGRESSIVE_SPINS = ScopeKey.of("aggressiveSpins");

    /** Two rules as close name a loop a spin and a working loop, and nothing says which wins: the caller refuses it. */
    static final class Tie extends RuntimeException {
        Tie() {
            super(null, null, false, false);
        }
    }

    /**
     * Loops of the JDK's that wait and change something on each turn, unless a rule names them. A worker of a {@code
     * ForkJoinPool} that sees a task in a queue, whose taker has yet to say that it took it, goes idle and wakes itself,
     * again and again, until it has: a run where the taker was held back there never ended.
     * A thread that waits for a parallel computation looks through the queues for a task of it to help with
     * ({@code helpComplete}), and sees such a task, not yet taken, in the same way. So does a worker that joins a task
     * another took ({@code helpJoin}), where one of the other's has a slot and isn't in it yet.
     */
    private static final java.util.Set<String> KNOWN_SPINS = java.util.Set.of(
            "java.util.concurrent.ForkJoinPool#runWorker[1]",
            "java.util.concurrent.ForkJoinPool#helpComplete[1]",
            "java.util.concurrent.ForkJoinPool#helpJoin[1]");

    public static final LoopRules NONE = new LoopRules(List.of(), List.of(), List.of(), true);

    /** How a loop is treated: as the rewriter and the engine find it, as a spin, as work, or aggressively. */
    public enum Treat {
        FOUND,
        SPIN,
        WORK,
        AGGRESSIVE,
        /** A spin rule and a working rule name it as closely (a line's and an index's): refused when it is reached. */
        TIE
    }

    public LoopRules {
        spins = List.copyOf(spins);
        working = List.copyOf(working);
        aggressive = List.copyOf(aggressive);
        for (String rule : spins) {
            check(rule);
        }
        for (String rule : working) {
            check(rule);
        }
        for (String rule : aggressive) {
            check(rule);
        }
    }

    public LoopRules(List<String> spins, List<String> working, boolean heuristic) {
        this(spins, working, List.of(), heuristic);
    }

    private static final String FORMS =
            "a loop rule is \"pkg.Class#method[n]\", \"pkg.Class#method:line\", \"pkg.Class#method\", \"pkg.Class#*\" or \"pkg.*\": ";

    /** Throws if {@code rule} doesn't name loops as the class's documentation says. */
    public static void check(String rule) {
        if (rule.endsWith(".*") && rule.indexOf('#') < 0) {
            String pkg = rule.substring(0, rule.length() - 2);
            if (pkg.isEmpty() || pkg.startsWith(".") || pkg.endsWith(".") || pkg.contains("..") || pkg.contains("*")) {
                throw new IllegalArgumentException(FORMS + rule);
            }
            return;
        }
        int hash = rule.indexOf('#');
        String method = hash < 0 ? "" : rule.substring(hash + 1);
        int colon = method.indexOf(':');
        int bracket = method.indexOf('[');
        boolean ok = hash > 0
                && !method.isEmpty()
                && !method.startsWith(":")
                && !method.startsWith("[")
                && !(colon >= 0 && bracket >= 0);
        if (ok && colon >= 0) {
            ok = !method.substring(0, colon).equals("*") && isNumber(method.substring(colon + 1));
        }
        if (ok && bracket >= 0) {
            ok = !method.substring(0, bracket).equals("*")
                    && method.endsWith("]")
                    && isNumber(method.substring(bracket + 1, method.length() - 1))
                    && Integer.parseInt(method.substring(bracket + 1, method.length() - 1)) >= 1;
        }
        if (!ok) {
            throw new IllegalArgumentException(FORMS + rule);
        }
    }

    private static boolean isNumber(String s) {
        return !s.isEmpty() && s.length() < 10 && s.chars().allMatch(Character::isDigit);
    }

    /** These rules with {@code rule} added to the spins (or, with {@code spin} false, the working loops). */
    public LoopRules with(String rule, boolean spin) {
        check(rule);
        for (String other : spin ? working : spins) {
            if (Scope.parse(other).equals(Scope.parse(rule))) {
                throw new IllegalArgumentException(rule + " is both a spin and a working loop: give one");
            }
        }
        List<String> s = new java.util.ArrayList<>(spins), w = new java.util.ArrayList<>(working);
        (spin ? s : w).add(rule);
        return new LoopRules(s, w, aggressive, heuristic);
    }

    /** These rules with {@code rule} added to the aggressive ones. */
    public LoopRules withAggressive(String rule) {
        check(rule);
        List<String> a = new java.util.ArrayList<>(aggressive);
        a.add(rule);
        return new LoopRules(spins, working, a, heuristic);
    }

    public LoopRules heuristic(boolean on) {
        return new LoopRules(spins, working, aggressive, on);
    }

    /** As {@link #treat(String, String, int, int)}, for a loop whose place among the method's loops isn't known. */
    public Treat treat(String className, String method, int line) {
        return treat(className, method, line, -1);
    }

    /**
     * How the {@code nth} loop (from 1), at {@code line}, of {@code className}'s {@code method} is treated: as the
     * rules say, as a table of scopes ({@link #SPIN}, {@link #AGGRESSIVE_SPINS}), whose closest rule wins.
     */
    public Treat treat(String className, String method, int line, int nth) {
        ScopeTable rules = table();
        Boolean spin;
        try {
            spin = rules.get(SPIN, className, method, line, nth);
        } catch (Tie t) {
            return Treat.TIE;
        }
        if (spin == null) {
            if (heuristic && KNOWN_SPINS.contains(className.replace('/', '.') + "#" + method + "[" + nth + "]")) {
                return Treat.SPIN;
            }
            if (Boolean.TRUE.equals(rules.get(AGGRESSIVE_SPINS, className, method, line, nth))) {
                return Treat.AGGRESSIVE;
            }
            return heuristic ? Treat.FOUND : Treat.WORK;
        }
        return spin ? Treat.SPIN : Treat.WORK;
    }

    /** The spin and working rules that name a loop: what a {@link Treat#TIE} says. */
    public List<String> naming(String className, String method, int line, int nth) {
        List<String> out = new java.util.ArrayList<>();
        for (String r : spins) {
            if (Scope.parse(r).matches(className.replace('/', '.'), method, line, nth)) {
                out.add("spinLoop(" + r + ")");
            }
        }
        for (String r : working) {
            if (Scope.parse(r).matches(className.replace('/', '.'), method, line, nth)) {
                out.add("workingLoop(" + r + ")");
            }
        }
        return out;
    }

    /** The rules as settings per scope. */
    private ScopeTable table() {
        if (spins.isEmpty() && working.isEmpty() && aggressive.isEmpty()) {
            return ScopeTable.EMPTY;
        }
        return ScopeTable.builder()
                .put(spins, SPIN, true)
                .put(working, SPIN, false)
                .put(aggressive, AGGRESSIVE_SPINS, true)
                .build();
    }
}
