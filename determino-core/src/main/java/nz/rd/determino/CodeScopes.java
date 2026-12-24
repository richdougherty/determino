package nz.rd.determino;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import nz.rd.determino.internal.sandbox.Machine;
import nz.rd.determino.internal.sandbox.ScopedAnomaly;

/**
 * The options a scenario gives per scope of code ({@code hoistedReads(scope)}, {@code loadBuffering(scope)},
 * {@code compilerReorderings(scope)} and its parts, {@code spuriousCasFailures(scope)}), worked out for one class's
 * code at a time and remembered: what {@link Machine} asks at an access, once per class and run.
 *
 * <p>At a class, each option is as the closest scope that names the class gives it; where none does, as for the whole
 * program (as set by {@code x(boolean)}, else as the edition has it; a part of the compiler layer or
 * {@code hoistedReads} that is neither set nor in the edition is on where the layer is, class by class). A part
 * applies only where the layer is on too, and under x86_64 so does load buffering. The program-wide value is for
 * every class inside, the JDK classes brought inside included, as it is for every setting per scope.
 */
final class CodeScopes implements ScopedAnomaly.Scopes {
    /** Each option that takes a scope of code ({@link Option#codeScoped()}), with the anomaly it is to the machine. */
    static final Map<Option<?>, ScopedAnomaly> ANOMALIES = anomalies();

    private static Map<Option<?>, ScopedAnomaly> anomalies() {
        Map<Option<?>, ScopedAnomaly> m = new java.util.LinkedHashMap<>();
        m.put(Option.LOAD_BUFFERING, ScopedAnomaly.LOAD_BUFFERING);
        m.put(Option.COMPILER_REORDERINGS, ScopedAnomaly.COMPILED);
        m.put(Option.HOISTED_READS, ScopedAnomaly.HOISTING);
        m.put(Option.STORE_SCHEDULING, ScopedAnomaly.STORE_SCHEDULING);
        m.put(Option.LOAD_SCHEDULING, ScopedAnomaly.LOAD_SCHEDULING);
        m.put(Option.LOCK_ELISION, ScopedAnomaly.LOCK_ELISION);
        m.put(Option.LOCK_COARSENING, ScopedAnomaly.LOCK_COARSENING);
        m.put(Option.SPURIOUS_CAS_FAILURES, ScopedAnomaly.SPURIOUS_CAS);
        return Collections.unmodifiableMap(m);
    }

    private final Settings settings;
    private final Map<String, Set<ScopedAnomaly>> byClass = new ConcurrentHashMap<>();
    private final Set<ScopedAnomaly> root;

    CodeScopes(Settings settings) {
        this.settings = settings;
        this.root = anomaliesAt(null);
    }

    @Override
    public Set<ScopedAnomaly> at(String codeClass) {
        return codeClass == null ? root : byClass.computeIfAbsent(codeClass, this::anomaliesAt);
    }

    /** {@code w}'s value as the closest scope that names {@code codeClass} gives it, or null if none does (or the class isn't known). */
    private Boolean scope(Option<?> w, String codeClass) {
        Rules.Rule r = codeClass == null ? null : settings.rules.scopeAt(w, codeClass);
        return r == null ? null : (Boolean) r.value();
    }

    private Set<ScopedAnomaly> anomaliesAt(String codeClass) {
        Boolean l = scope(Option.COMPILER_REORDERINGS, codeClass);
        boolean layer = l != null ? l : settings.on(Option.COMPILER_REORDERINGS);
        Set<ScopedAnomaly> applying = EnumSet.noneOf(ScopedAnomaly.class);
        if (layer) {
            applying.add(ScopedAnomaly.COMPILED);
        }
        for (Option<?> w : ANOMALIES.keySet()) {
            if (w == Option.COMPILER_REORDERINGS) {
                continue;
            }
            Boolean scoped = scope(w, codeClass);
            boolean on = scoped != null
                    ? scoped
                    : settings.followsLayer(w) ? layer && w.acceptsModel(settings) : settings.on(w);
            if (w.requires() == Option.COMPILER_REORDERINGS
                    || w == Option.LOAD_BUFFERING && settings.memoryModel == MemoryModel.X86_64) {
                on &= layer; // A part of the layer; and x86_64 buffers no load without it.
            }
            if (on) {
                applying.add(ANOMALIES.get(w));
            }
        }
        return Collections.unmodifiableSet(applying);
    }

    /**
     * Whether {@code w} is on for some class's code, or may be: for the whole program, in some scope, or following a
     * layer that is. What the machine's barriers and bookkeeping go by, which must be kept wherever any code may
     * reorder.
     */
    static boolean anywhere(Option<?> w, Settings s) {
        boolean on = s.on(w)
                || givenOn(w, s)
                || s.followsLayer(w) && w.acceptsModel(s) && anywhere(Option.COMPILER_REORDERINGS, s);
        if (w.requires() == Option.COMPILER_REORDERINGS
                || w == Option.LOAD_BUFFERING && s.memoryModel == MemoryModel.X86_64) {
            on &= anywhere(Option.COMPILER_REORDERINGS, s);
        }
        return on;
    }

    /** Whether some scope gives {@code w} on. */
    static boolean givenOn(Option<?> w, Settings s) {
        return s.rules.userScopes(w).stream().anyMatch(r -> Boolean.TRUE.equals(r.value()));
    }
}
