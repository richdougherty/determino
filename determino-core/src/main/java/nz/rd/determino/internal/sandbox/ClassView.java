package nz.rd.determino.internal.sandbox;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import nz.rd.determino.Treatment.ConcurrentUse;
import nz.rd.determino.Treatment.Ordering;
import nz.rd.determino.Treatment.State;
import nz.rd.determino.Treatment.Steps;
import nz.rd.determino.internal.scope.JdkScopes;
import nz.rd.determino.internal.scope.ScopeTable;
import nz.rd.determino.internal.scope.Scoped;

/**
 * How one class is treated, as the four treatment options resolve at it ({@link nz.rd.determino.Treatment}), and the
 * three settings per scope its code is rewritten for: what the rewriter and the runtime ask of a class, resolved once
 * per program ({@link Program#view}), so that they can't disagree. The same record for a program class, a JDK copy (by
 * its surrogate name) and a JDK class of the host's.
 *
 * @param sequentialFields the fields the class declares are accessed as if volatile: a scope of the memory model
 *     gives the class SEQUENTIAL, and the class is stepped inside ({@code memoryModel(scope)=SEQUENTIAL})
 * @param unsteppedArrays the class's code leaves its array loads and stores to the JVM ({@code unsteppedArrays})
 * @param pendingLoads the class's code may leave a plain field load pending ({@code pendingLoads})
 * @param useExplored a call into one object of the class is a step on that object, and no fence: a class that isn't
 *     thread-safe, whose concurrent use the scenario has explored, not reported
 */
public record ClassView(
        State state,
        Steps steps,
        Ordering ordering,
        ConcurrentUse concurrentUse,
        boolean sequentialFields,
        boolean unsteppedArrays,
        boolean pendingLoads,
        boolean useExplored) {
    /** The host's class, called as it is: an array's, and a class of the host's whose call orders nothing. */
    public static final ClassView STATELESS = of(nz.rd.determino.Treatment.STATELESS);

    public ClassView {
        Objects.requireNonNull(state);
        Objects.requireNonNull(steps);
        Objects.requireNonNull(ordering);
        Objects.requireNonNull(concurrentUse);
    }

    /** The four treatment values, and none of the three settings per scope. */
    public ClassView(State state, Steps steps, Ordering ordering, ConcurrentUse concurrentUse) {
        this(state, steps, ordering, concurrentUse, false, false, false, false);
    }

    /** Whether its four treatment values are the preset {@code t}'s (the settings per scope aside). */
    public boolean is(nz.rd.determino.Treatment t) {
        return state == t.state()
                && steps == t.steps()
                && ordering == t.ordering()
                && concurrentUse == t.concurrentUse();
    }

    /** A preset's four values. */
    public static ClassView of(nz.rd.determino.Treatment t) {
        return new ClassView(t.state(), t.steps(), t.ordering(), t.concurrentUse());
    }

    /** Each run has its own copy of the class: its own statics, its own initialisation, the sandbox's hashes. */
    public boolean ownCopy() {
        return state == State.PER_RUN;
    }

    /** Threads can switch inside the class's code: its fields are locations, its locks, parks and waits steps. */
    public boolean steppedInside() {
        return steps == Steps.INSIDE;
    }

    /** A call into the class, whose code isn't stepped, is a place to switch threads and a fence. */
    public boolean callSynchronises() {
        return ordering == Ordering.SYNCHRONISED;
    }

    /** Two threads calling into one object of the class with nothing ordering them, one changing it, ends the run. */
    public boolean useChecked() {
        return concurrentUse == ConcurrentUse.REPORTED;
    }

    /** Whether a call into an object of the class is a use of it that the run takes note of: checked, or a step. */
    public boolean useSeen() {
        return useChecked() || useExplored;
    }

    /**
     * Why this class can't take {@code value} for {@code option}, as the options before it resolved here, or null if it
     * can (another rule may still win). {@code program}: the class is the program's own.
     */
    String refuses(nz.rd.determino.Option<?> option, Object value, boolean program) {
        if (option == nz.rd.determino.Option.STATE && value != state) {
            return value == State.HOST
                    ? (program ? "is the program's own class" : "is a copy of the JDK's")
                            + ", each run's (state=PER_RUN): sharing it across runs (state=HOST, as "
                            + nz.rd.determino.Treatment.STATELESS.name() + ") needs a loader every run shares, which is"
                            + " later work"
                    : "is the host's class, which every run shares (state=HOST): only treat("
                            + nz.rd.determino.Treatment.UNDER_TEST
                            + ", ...) brings a JDK"
                            + " class inside, as the run's own";
        }
        if (option == nz.rd.determino.Option.STEPS && value != Steps.NONE && state != State.PER_RUN) {
            return "is the host's class, which every run shares (state=HOST): steps=" + value + " needs state=PER_RUN";
        }
        if (option == nz.rd.determino.Option.ORDERING && (value == Ordering.AS_CODED) != (steps == Steps.INSIDE)) {
            return "is steps=" + steps + ": ordering=AS_CODED goes with steps=INSIDE, and only with it";
        }
        if (option == nz.rd.determino.Option.CONCURRENT_USE
                && value == ConcurrentUse.REPORTED
                && !(steps == Steps.AT_CALLS && ordering == Ordering.NONE)) {
            return "is steps=" + steps + ", ordering=" + ordering + ": concurrentUse=REPORTED needs steps=AT_CALLS and"
                    + " ordering=NONE";
        }
        return null;
    }

    /** The preset's name where it is one, else the four values. */
    @Override
    public String toString() {
        for (nz.rd.determino.Treatment t : nz.rd.determino.Treatment.values()) {
            if (is(t)) {
                return t.name();
            }
        }
        String four = null;
        for (nz.rd.determino.Treatment t : nz.rd.determino.Treatment.values()) {
            if (is(t)) {
                four = t.name();
            }
        }
        if (four == null) {
            four = "state=" + state + " steps=" + steps + " ordering=" + ordering + " concurrentUse=" + concurrentUse;
        }
        return four
                + (sequentialFields ? " sequentialFields" : "")
                + (unsteppedArrays ? " unsteppedArrays" : "")
                + (pendingLoads ? " pendingLoads" : "");
    }

    /**
     * Resolves classes' views from the rules that give the four options, and keeps them. A view is resolved option by
     * option, in table order (state, steps, ordering, concurrentUse). For each option the rules that name the class
     * are taken in rank order: a pattern before a run value, then the USER layer before the BUILT_IN one, then the
     * closer scope; the first whose value the options resolved before it allow is the value ({@link #first}).
     *
     * <p>The BUILT_IN layer:
     *
     * <ul>
     *   <li>the run value {@code treat=UNDER_TEST}: the program's classes, and any no pattern names;
     *   <li>{@code jdk} (the JDK's classes by their own names, which every run shares, and arrays): {@code state=HOST},
     *       {@code ordering=SYNCHRONISED} (a call into a class no one has reviewed may synchronise);
     *   <li>the JDK's copies (surrogate names): {@code state=PER_RUN}, {@code concurrentUse=REPORTED};
     *   <li>the JDK table's lines, closer than those: {@code sync} and {@code no-sync} give {@code ordering}
     *       ({@link JdkTable#callSynchronises}), {@code immutable} gives {@code concurrentUse=EXPLORED}, and
     *       {@code unstepped} with the JDK's groups ({@code builtIn}'s {@link JdkScopes#STEPPED_INSIDE}, by the outer
     *       class) gives {@code steps}.
     * </ul>
     *
     * The USER layer, as the scenario has it: its rules of the four options ({@code rules}: {@code Sandbox.treat},
     * patterns ranked before the BUILT_IN layer's patterns, a run value after every pattern but before the BUILT_IN run
     * value), and the JDK classes it brings inside ({@code steps=INSIDE}, {@code user}'s
     * {@link JdkScopes#STEPPED_INSIDE}). {@code concurrentUse(**)=EXPLORED} turns the concurrent-use check off. A program
     * class takes {@code state=PER_RUN} only, a copy PER_RUN and any other class HOST, whatever the rules say.
     *
     * <p>The checks, each reading only options before it: {@code steps} other than NONE needs {@code state=PER_RUN};
     * {@code ordering=AS_CODED} exactly where {@code steps=INSIDE}; {@code concurrentUse=REPORTED} needs
     * {@code steps=AT_CALLS} and {@code ordering=NONE}. Where no rule passes, the option's unset value: PER_RUN, NONE,
     * NONE, EXPLORED.
     */
    static final class Views {
        private final JdkTable table;
        private final List<Rewriting.TreatmentRule> rules;
        private final ScopeTable user;
        private final ScopeTable builtIn;
        private final Scoped<Boolean> sequential;
        private final Scoped<Boolean> arrays;
        private final Scoped<Boolean> pending;
        private final ScopeTable sequentialTable;
        private final ScopeTable arraysTable;
        private final ScopeTable pendingTable;
        private final Map<String, ClassView> views = new ConcurrentHashMap<>();

        /**
         * @param table the edition's JDK table: its {@code sync}, {@code no-sync} and {@code immutable} lines
         * @param rules the USER layer's rules of the four options, in the order given
         * @param user the USER layer's {@code steps}, as {@link JdkScopes#STEPPED_INSIDE}
         * @param builtIn the BUILT_IN layer's {@code steps}, as {@link JdkScopes#STEPPED_INSIDE}
         * @param rewriting the three settings per scope ({@link Rewriting#sequentialFields},
         *     {@link Rewriting#unsteppedArrays}, {@link Rewriting#pendingLoads}), or null for none
         */
        Views(
                JdkTable table,
                List<Rewriting.TreatmentRule> rules,
                ScopeTable user,
                ScopeTable builtIn,
                Rewriting rewriting) {
            this.table = table;
            this.rules = rules;
            this.user = user;
            this.builtIn = builtIn;
            this.sequential = rewriting == null ? Scoped.none() : rewriting.sequentialFields();
            this.arrays = rewriting == null ? Scoped.none() : rewriting.unsteppedArrays();
            this.pending = rewriting == null ? Scoped.none() : rewriting.pendingLoads();
            this.sequentialTable = sequential.table();
            this.arraysTable = arrays.table();
            this.pendingTable = pending.table();
        }

        /** The view of a class (internal name; a copy by its surrogate name), resolved once. */
        ClassView of(String internalName) {
            ClassView v = views.get(internalName);
            if (v == null) {
                v = resolve(internalName);
                views.put(internalName, v);
            }
            return v;
        }

        private ClassView resolve(String n) {
            boolean copy = n.startsWith(Program.SURROGATE);
            String jdk = copy ? n.substring(Program.SURROGATE.length()) : n;
            boolean host = !copy && !ClassFacts.isGuest(n); // The jdk pattern's, by their own names.
            boolean jdkPattern = copy || host;

            String named = jdk.replace('/', '.'); // As a scope names it: a copy by the JDK class's own name.
            // A JDK class's state is a fact of the run's loader for now: a copy is the run's, any other the host's. A
            // program class may be given PER_RUN only: HOST needs a loader every run shares (later work).
            State state = copy
                    ? State.PER_RUN
                    : host
                            ? State.HOST
                            : first(
                                    s -> s == State.PER_RUN,
                                    State.PER_RUN,
                                    userPattern(nz.rd.determino.Option.STATE, named),
                                    userRun(nz.rd.determino.Option.STATE),
                                    State.PER_RUN);

            int dollar = jdk.indexOf('$');
            String outer = dollar < 0 ? jdk : jdk.substring(0, dollar);
            Steps steps = first(
                    s -> s == Steps.NONE || state == State.PER_RUN,
                    Steps.NONE,
                    userPattern(nz.rd.determino.Option.STEPS, named),
                    steps(user.get(JdkScopes.STEPPED_INSIDE, outer)),
                    steps(builtIn.get(JdkScopes.STEPPED_INSIDE, outer)),
                    userRun(nz.rd.determino.Option.STEPS),
                    Steps.INSIDE);

            Ordering tableWord = jdkPattern && table.reviewed(jdk)
                    ? (table.callSynchronises(jdk) ? Ordering.SYNCHRONISED : Ordering.NONE)
                    : null;
            Ordering ordering = first(
                    o -> (o == Ordering.AS_CODED) == (steps == Steps.INSIDE),
                    Ordering.NONE,
                    userPattern(nz.rd.determino.Option.ORDERING, named),
                    tableWord,
                    jdkPattern ? Ordering.SYNCHRONISED : null,
                    userRun(nz.rd.determino.Option.ORDERING),
                    Ordering.AS_CODED);

            boolean outside = host && OutsideUses.CLASSES.contains(n); // The host's code, and its use seen all the same.
            ConcurrentUse concurrentUse = first(
                    c -> c != ConcurrentUse.REPORTED || outside || steps == Steps.AT_CALLS && ordering == Ordering.NONE,
                    ConcurrentUse.EXPLORED,
                    userPattern(nz.rd.determino.Option.CONCURRENT_USE, named),
                    jdkPattern && table.immutable(jdk) ? ConcurrentUse.EXPLORED : null,
                    copy || outside ? ConcurrentUse.REPORTED : null,
                    userRun(nz.rd.determino.Option.CONCURRENT_USE),
                    ConcurrentUse.EXPLORED);

            // The settings per scope: the closest scope that names the class, else the program-wide value, which covers
            // every class stepped inside (the program's own and the JDK's brought inside alike), and no other. Only a
            // class stepped inside has fields the model sees: "**" names the rest too.
            boolean covered = steps == Steps.INSIDE;
            return new ClassView(
                    state,
                    steps,
                    ordering,
                    concurrentUse,
                    covered && at(sequential, sequentialTable, named, covered),
                    at(arrays, arraysTable, named, covered),
                    at(pending, pendingTable, named, covered),
                    (state == State.PER_RUN && steps == Steps.AT_CALLS || outside)
                            && ordering == Ordering.NONE
                            && concurrentUse == ConcurrentUse.EXPLORED
                            && !(jdkPattern && table.immutable(jdk)));
        }

        /** {@code setting} at the class {@code named} ({@link Scoped#at}). */
        private static boolean at(Scoped<Boolean> setting, ScopeTable table, String named, boolean covered) {
            return !setting.isEmpty() && setting.at(table, named, covered, false);
        }

        /**
         * The value of the USER layer's closest pattern of {@code option} that names {@code className} (binary; a copy
         * by the JDK class's own name), or null if none does. Of two equally close, the one given later.
         */
        @SuppressWarnings("unchecked")
        private <T> T userPattern(nz.rd.determino.Option<T> option, String className) {
            Rewriting.TreatmentRule best = null;
            for (Rewriting.TreatmentRule r : rules) {
                if (r.option() == option
                        && r.scope() != null
                        && r.scope().matchesClass(className)
                        && (best == null || r.scope().compareTo(best.scope()) >= 0)) {
                    best = r;
                }
            }
            return best == null ? null : (T) best.value();
        }

        /** The USER layer's run value of {@code option}, or null if it gives none. */
        @SuppressWarnings("unchecked")
        private <T> T userRun(nz.rd.determino.Option<T> option) {
            T v = null;
            for (Rewriting.TreatmentRule r : rules) {
                if (r.option() == option && r.scope() == null) {
                    v = (T) r.value();
                }
            }
            return v;
        }

        /** {@link JdkScopes#STEPPED_INSIDE}'s value as {@code steps}: true INSIDE, false AT_CALLS, null none. */
        private static Steps steps(Boolean steppedInside) {
            return steppedInside == null ? null : steppedInside ? Steps.INSIDE : Steps.AT_CALLS;
        }

        /**
         * The first of {@code ranked} (the values of the rules that name a class, highest rank first; null where a
         * source names it not) that {@code allowed} lets through; {@code unset} if none does.
         */
        @SafeVarargs
        private static <T> T first(Predicate<T> allowed, T unset, T... ranked) {
            for (T v : ranked) {
                if (v != null && allowed.test(v)) {
                    return v;
                }
            }
            return unset;
        }
    }
}
