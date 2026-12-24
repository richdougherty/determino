package nz.rd.determino.internal.sandbox;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import nz.rd.determino.Option;
import nz.rd.determino.internal.scope.Scope;
import nz.rd.determino.internal.scope.Scoped;

/**
 * Everything that decides how a program's classes are rewritten. Two scenarios with equal rewritings could share
 * their rewritten classes; a scenario that changes any of it gets a new {@link Program}, rewritten afresh. Immutable:
 * each {@code with...} method returns a changed copy.
 *
 * @param surrogates the JDK classes loaded as instrumented copies: binary names, or a package as
 *     {@code "java.util.concurrent.locks.*"}
 * @param collected whether the classes are rewritten for the run's own tracing collector ({@code Sandbox.preciseGc}):
 *     a hook at every frame's entry and exit, local store, call result and allocation. Slow, so only when asked for
 * @param lastUse with {@code collected}: whether a local stops holding its object where no path reads it again (a
 *     compiled frame's dead slot), and not only when its frame returns (an interpreter's). Both are answers a JVM gives
 * @param entryFaults whether the program's methods and static initialisers are places a fault may strike
 *     ({@code STACK_OVERFLOW} on entering a method, {@code CLASS_INIT} in an initialiser): a hook at each, so only for
 *     a scenario that asks
 * @param faultPoints methods, as {@code "pkg.Class$Inner#method"}, at whose entry and normal exits the program's own
 *     handler ({@code Guest.onFaultPoint}) is called, with the point and the receiver
 * @param probes probed methods ({@code Sandbox.probe}): {@code "pkg.Class$Inner#method"}, or {@code "pkg.Class#*"} for
 *     every method the class declares; each entry is recorded, if the run is recording
 * @param sequentialFields whose fields are accessed as if volatile ({@code Sandbox.memoryModel(scope, SEQUENTIAL)}),
 *     matched against the field's declaring class
 * @param unsteppedArrays whose code accesses arrays unmodelled ({@code Sandbox.unsteppedArrays}): an element load or
 *     store there is the JVM's own, with no step and no memory model. Matched against the code's class
 * @param pendingLoads whose code may leave a plain field load pending until its value's first use
 *     ({@code Sandbox.pendingLoads}). Matched against the code's class
 * @param treatments the USER layer's rules of the treatment options, in the order given: which classes are stepped
 *     inside, at calls, or the host's ({@code ClassView})
 * @param jdk the edition's JDK table ({@code Edition}): what each JDK class is, where that changes outcomes
 */
public record Rewriting(
        List<String> surrogates,
        boolean collected,
        boolean lastUse,
        boolean entryFaults,
        Set<String> faultPoints,
        Set<String> probes,
        Scoped<Boolean> sequentialFields,
        Scoped<Boolean> unsteppedArrays,
        Scoped<Boolean> pendingLoads,
        List<TreatmentRule> treatments,
        JdkTable jdk) {

    /**
     * A USER rule of one of the treatment options ({@code Option.STATE}, {@code STEPS}, {@code ORDERING},
     * {@code CONCURRENT_USE}): the value for the classes {@code scope} names, or for the run ({@code scope} null).
     */
    public record TreatmentRule(nz.rd.determino.Option<?> option, Scope scope, Enum<?> value) {
        public TreatmentRule {
            Objects.requireNonNull(option);
            Objects.requireNonNull(value);
        }
    }

    /** The classes as they are written, with only what every run needs: nothing inside, nothing extra. */
    public static final Rewriting NONE = new Rewriting(
            List.of(),
            false,
            false,
            false,
            Set.of(),
            Set.of(),
            Scoped.none(),
            Scoped.none(),
            Scoped.none(),
            List.of(),
            JdkTable.E2026_12_TABLE);

    public Rewriting {
        surrogates = List.copyOf(surrogates);
        faultPoints = Set.copyOf(faultPoints);
        probes = Set.copyOf(probes);
        Objects.requireNonNull(sequentialFields);
        Objects.requireNonNull(unsteppedArrays);
        Objects.requireNonNull(pendingLoads);
        treatments = List.copyOf(treatments);
        Objects.requireNonNull(jdk);
    }

    /** With the edition's JDK table. */
    public Rewriting withJdk(JdkTable jdk) {
        return new Rewriting(
                surrogates,
                collected,
                lastUse,
                entryFaults,
                faultPoints,
                probes,
                sequentialFields,
                unsteppedArrays,
                pendingLoads,
                treatments,
                jdk);
    }

    /** With the USER layer's treatment rules ({@link #treatments}), in the order given. */
    public Rewriting withTreatments(List<TreatmentRule> treatments) {
        return new Rewriting(
                surrogates,
                collected,
                lastUse,
                entryFaults,
                faultPoints,
                probes,
                sequentialFields,
                unsteppedArrays,
                pendingLoads,
                treatments,
                jdk);
    }

    public Rewriting withSurrogates(List<String> surrogates) {
        return new Rewriting(
                surrogates,
                collected,
                lastUse,
                entryFaults,
                faultPoints,
                probes,
                sequentialFields,
                unsteppedArrays,
                pendingLoads,
                treatments,
                jdk);
    }

    /** With the run's own collector on or off, and its locals' lifetimes as given ({@link #lastUse}). */
    public Rewriting withCollected(boolean collected, boolean lastUse) {
        return new Rewriting(
                surrogates,
                collected,
                lastUse,
                entryFaults,
                faultPoints,
                probes,
                sequentialFields,
                unsteppedArrays,
                pendingLoads,
                treatments,
                jdk);
    }

    public Rewriting withEntryFaults(boolean entryFaults) {
        return new Rewriting(
                surrogates,
                collected,
                lastUse,
                entryFaults,
                faultPoints,
                probes,
                sequentialFields,
                unsteppedArrays,
                pendingLoads,
                treatments,
                jdk);
    }

    public Rewriting withFaultPoints(Set<String> faultPoints) {
        return new Rewriting(
                surrogates,
                collected,
                lastUse,
                entryFaults,
                faultPoints,
                probes,
                sequentialFields,
                unsteppedArrays,
                pendingLoads,
                treatments,
                jdk);
    }

    public Rewriting withProbes(Set<String> probes) {
        return new Rewriting(
                surrogates,
                collected,
                lastUse,
                entryFaults,
                faultPoints,
                probes,
                sequentialFields,
                unsteppedArrays,
                pendingLoads,
                treatments,
                jdk);
    }

    /**
     * The scoped setting kept for {@code option}: {@link Option#MEMORY_MODEL}'s SEQUENTIAL fields,
     * {@link Option#UNSTEPPED_ARRAYS} or {@link Option#PENDING_LOADS}.
     */
    public Scoped<Boolean> scoped(Option<?> option) {
        if (option == Option.MEMORY_MODEL) {
            return sequentialFields;
        }
        if (option == Option.UNSTEPPED_ARRAYS) {
            return unsteppedArrays;
        }
        if (option == Option.PENDING_LOADS) {
            return pendingLoads;
        }
        throw new IllegalArgumentException(option + " is not decided when classes are rewritten");
    }

    /** With the scoped setting kept under {@code option} ({@link #scoped}) replaced by {@code value}. */
    public Rewriting withScoped(Option<?> option, Scoped<Boolean> value) {
        scoped(option); // Refuses an option that isn't one of the three.
        return new Rewriting(
                surrogates,
                collected,
                lastUse,
                entryFaults,
                faultPoints,
                probes,
                option == Option.MEMORY_MODEL ? value : sequentialFields,
                option == Option.UNSTEPPED_ARRAYS ? value : unsteppedArrays,
                option == Option.PENDING_LOADS ? value : pendingLoads,
                treatments,
                jdk);
    }
}
