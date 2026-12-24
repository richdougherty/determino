package nz.rd.determino.internal.sandbox;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import nz.rd.determino.Fault;
import nz.rd.determino.internal.engine.Ctx;

/**
 * The faults a scenario injects ({@code Sandbox.faults}): where each may strike, as a choice of the oracle's, and the
 * handlers the program gives for its fault points ({@code Guest.onFaultPoint}).
 */
final class Faults {
    private final Machine machine;
    /** {@code Guest.onFaultPoint}'s handler, by the process (its class loader) that gave it. */
    final Map<ClassLoader, BiConsumer<String, Object>> handlers = new IdentityHashMap<>();
    /** Threads running a fault handler: a fault point it reaches itself isn't reported to it. */
    final Set<Ctx> inHandler = Collections.newSetFromMap(new IdentityHashMap<>());
    /**
     * The OutOfMemoryErrors made in the run: by rewritten code (the program's {@code new},
     * a JDK copy's), by an injected fault, by the run's collector. Any other that a handler of the program's sees
     * was the host JVM's ({@link #hostError}).
     */
    private final WeakIdentityMap<Boolean> made = new WeakIdentityMap<>();

    Faults(Machine machine) {
        this.machine = machine;
    }

    /** {@code e} was made in the run ({@link FaultsRt#made}): the program's own, or the run's. */
    void made(Throwable e) {
        made.put(e, Boolean.TRUE);
    }

    /**
     * A handler of the program's has caught {@code e}. An OutOfMemoryError the run didn't make was thrown by the host
     * JVM, where its own heap ran out: which allocation failed is the host's doing, and no schedule could bring it
     * back. The run ends {@code UNSUPPORTED}, saying how to model it instead. One the run made is the program's to
     * handle, as on a JVM.
     *
     * <p>A StackOverflowError the host throws is left to the program: an unbounded recursion is a
     * bug of the program's whatever the depth, so it is the program's to catch, as on a JVM. How deep
     * the recursion got is the host's, and an outcome that depends on it may not replay on another host or JVM.
     */
    void handled(Ctx ctx, Throwable e) {
        if (!(e instanceof OutOfMemoryError) || made.get(e) != null) {
            return;
        }
        machine.unsupported(
                ctx,
                "an OutOfMemoryError the host JVM threw at an allocation its own heap refused (not modelled: the"
                        + " heap is the host's; give the run one with heapSize(bytes), or inject the failure with"
                        + " faults(p, \"*\", Fault.OUT_OF_MEMORY))");
    }

    private MachineOptions internalErrorsFor;
    private boolean internalErrors;

    private MachineOptions options() {
        return machine.config.options();
    }

    /** A fresh throwable of this kind, saying it was injected: made in the run, where one is, and so the run's own. */
    static Error create(Fault kind) {
        Error e =
                switch (kind) {
                    case OUT_OF_MEMORY -> new OutOfMemoryError("Java heap space (injected by determino)");
                    case STACK_OVERFLOW -> new StackOverflowError("injected by determino");
                    case INTERNAL_ERROR -> new InternalError("injected by determino");
                    case THREAD_START -> new OutOfMemoryError(
                            "unable to create native thread: possibly out of memory or process/resource limits reached (injected by determino)");
                    case CLASS_INIT -> new Fault.InjectedInitFailure();
                };
        FaultsRt.made(e);
        return e;
    }

    /**
     * Whether a fault of this kind happens here: a {@code Resolve} choice, where the scenario injects it, on its
     * threads, outside static initialisers. Option 0, the usual, is that nothing fails.
     */
    boolean fault(Ctx ctx, Fault kind, String where) {
        return options().faults().contains(kind)
                && !machine.initialising(ctx)
                && options().faultThreads().test(ctx.name())
                && ctx.choose(
                                where,
                                List.of("succeeds", create(kind).toString()),
                                options().faultProbability())
                        == 1;
    }

    /**
     * Before a field or array access of the program's: an asynchronous VM error ({@code InternalError}) may strike
     * here, between any two of the thread's steps.
     */
    void internalError(Ctx ctx, Sites.Site site) {
        MachineOptions o = options();
        if (o != internalErrorsFor) { // Before every field access: a set lookup only when the options change.
            internalErrorsFor = o;
            internalErrors = o.faults().contains(Fault.INTERNAL_ERROR);
        }
        if (internalErrors
                && !machine.engine().over()
                && fault(ctx, Fault.INTERNAL_ERROR, "an access at " + site.where())) {
            throw create(Fault.INTERNAL_ERROR);
        }
    }

    /** On entry to a method of the program's: a {@code StackOverflowError} may strike here. */
    void methodEntry(Ctx ctx, int siteId) {
        if (options().faults().contains(Fault.STACK_OVERFLOW)
                && !machine.engine().over()
                && fault(
                        ctx,
                        Fault.STACK_OVERFLOW,
                        "entry to " + machine.site(siteId).where())) {
            throw create(Fault.STACK_OVERFLOW);
        }
    }

    /** A static initialiser that fails: the JVM remembers, and every later use of the class is a NoClassDefFoundError. */
    void classInit(Ctx ctx, int siteId) {
        // Not through fault(): that keeps out of initialisers, where a thread can't be switched. An outcome can be
        // chosen.
        if (options().faults().contains(Fault.CLASS_INIT)
                && !machine.engine().over()
                && options().faultThreads().test(ctx.name())
                && ctx.choose(
                                "the static initialiser of "
                                        + machine.site(siteId).owner(),
                                List.of("succeeds", "fails"),
                                options().faultProbability())
                        == 1) {
            throw create(Fault.CLASS_INIT);
        }
    }
}
