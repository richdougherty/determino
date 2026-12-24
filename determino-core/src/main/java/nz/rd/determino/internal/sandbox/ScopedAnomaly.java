package nz.rd.determino.internal.sandbox;

import java.util.Set;

/**
 * An anomaly a scenario may give per scope of code ({@code Sandbox.hoistedReads(scope)} and the like). Each is on for
 * the run if it is on for some class's code; whether it applies at an access is asked of the class whose code makes
 * it ({@link Scopes}), unless no anomaly is given per scope.
 */
public enum ScopedAnomaly {
    /** A plain read hoisted out of a loop ({@code hoistedReads}). */
    HOISTING,
    /** A plain read promised a value a later write gives it ({@code loadBuffering}). */
    LOAD_BUFFERING,
    /**
     * HotSpot's compiler layer ({@code compilerReorderings}, the typical and maximal anomalies): calls it doesn't
     * inline are compiler barriers, an instance final is a plain load, and under X86_64 a load may be promised its
     * value (load buffering). The four after it are its parts, each on only with it.
     */
    COMPILED,
    /**
     * Under X86_64, a plain store may reach memory ahead of the thread's earlier plain stores to other locations, back
     * to the last compiler barrier ({@link Tso#buffered}).
     */
    STORE_SCHEDULING,
    /**
     * Under X86_64, a plain load may return what memory held at any time since the thread's last compiler barrier
     * ({@link CompilerLayer#reordered}); under ARM64, loads of one field through references C2 can't prove the same
     * may go either way.
     */
    LOAD_SCHEDULING,
    /** A lock on an object that never escapes its method is elided ({@link Monitors#monitorEnterUnshared}). */
    LOCK_ELISION,
    /** Two synchronized blocks in a row on one object may be coarsened into one ({@link Monitors#monitorExitCoarsenable}). */
    LOCK_COARSENING,
    /** A weak compare-and-set that fails though the value matched ({@code spuriousCasFailures}). */
    SPURIOUS_CAS;

    /**
     * The anomalies that apply to a class's code: by binary name as a scope names it (null: not known, as for the whole
     * program). Asked once per class and run.
     */
    public interface Scopes {
        Set<ScopedAnomaly> at(String codeClass);
    }
}
