package nz.rd.determino.internal.sandbox;

import nz.rd.determino.internal.edition.E2026_12;
import nz.rd.determino.internal.scope.JdkScopes;
import nz.rd.determino.internal.scope.Scope;
import nz.rd.determino.internal.scope.ScopeKey;
import nz.rd.determino.internal.scope.ScopeTable;

/**
 * An edition's JDK table, read: what each JDK class is in a run where that changes outcomes (its {@code ordering},
 * the {@code steps} of a copy, {@code immutable}, and dependency ordering for the copies), over what the release knows
 * of each class ({@link nz.rd.determino.internal.jdk.JdkClasses}, {@link JdkScopes}). The words are
 * {@link E2026_12}'s. One object per table, holding what is cached by class under it, so that runs under two editions
 * can share a JVM: the host's classes' views ({@link #hostView}). A {@code Program} is rewritten under one table
 * ({@link Rewriting#jdk}), and its copies' answers are cached with it.
 */
public final class JdkTable {
    /** {@code sync} or {@code no-sync}; unset, not reviewed. */
    private static final ScopeKey<Boolean> CALL_SYNCHRONISES = ScopeKey.of("callSynchronises");

    private static final ScopeKey<Boolean> IMMUTABLE = ScopeKey.of("immutable");
    /**
     * Whether reads of an object's fields and elements are ordered after the loads that gave the reference, under
     * the Java memory model ({@code dependency-ordering}). Keyed on the object's class.
     */
    private static final ScopeKey<Boolean> ORDERS_DEPENDENCIES = ScopeKey.of("ordersDependencies");

    /** The 2026-12 editions' table. */
    public static final JdkTable E2026_12_TABLE = parse("2026-12", E2026_12.CLASSES, E2026_12.JAVA_UTIL);

    private final String name;
    /** The class lines' settings: {@code ordering}, {@code immutable}, {@code steps} and dependency ordering. */
    private final ScopeTable classes;
    /** java.util's group's {@code steps}, over {@link #classes}. */
    private final ScopeTable javaUtil;
    /** {@link #builtIn}'s two tables: without and with the common pool inside. */
    private final ScopeTable builtIn, builtInWithPool;
    /** The host's classes' views, the same for every program under this table. */
    final ClassView.Views hostViews;

    private JdkTable(String name, ScopeTable classes, ScopeTable javaUtil) {
        this.name = name;
        this.classes = classes;
        this.javaUtil = javaUtil;
        ScopeTable group = javaUtil.over(JdkScopes.JAVA_UTIL_SURROGATES); // java.util's collections: copies.
        this.builtIn = group.over(classes);
        this.builtInWithPool = group.over(JdkScopes.WITH_COMMON_POOL.over(classes));
        this.hostViews = new ClassView.Views(this, java.util.List.of(), ScopeTable.EMPTY, builtIn, null);
    }

    /** A table from its text: the class lines, and java.util's group's lines that go over them ({@link E2026_12}). */
    public static JdkTable parse(String name, String classes, String javaUtil) {
        return new JdkTable(name, read(classes), read(javaUtil));
    }

    /** This table with {@code lines} over its class lines: for a test's own edition. */
    public JdkTable with(String name, String lines) {
        return new JdkTable(name, read(lines).over(classes), javaUtil);
    }

    private static ScopeTable read(String text) {
        ScopeTable.Builder b = ScopeTable.builder();
        for (String line : text.split("\n")) {
            String[] words = line.strip().split("\\s+");
            if (words[0].isEmpty() || words[0].startsWith("#")) {
                continue;
            }
            Scope scope = Scope.parse(words[0]);
            for (int i = 1; i < words.length; i++) {
                switch (words[i]) {
                    case "sync" -> b.put(scope, CALL_SYNCHRONISES, true);
                    case "no-sync" -> b.put(scope, CALL_SYNCHRONISES, false);
                    case "unstepped" -> b.put(scope, JdkScopes.STEPPED_INSIDE, false);
                    case "stepped" -> b.put(scope, JdkScopes.STEPPED_INSIDE, true);
                    case "immutable" -> b.put(scope, IMMUTABLE, true);
                    case "dependency-ordering" -> b.put(scope, ORDERS_DEPENDENCIES, true);
                    default -> {
                        if (!words[i].startsWith("since=") && !words[i].startsWith("before=")) {
                            throw new IllegalStateException("JdkTable: " + words[i] + " in: " + line);
                        }
                    }
                }
            }
        }
        return b.build();
    }

    /**
     * Whether a call into a JDK class (binary or internal name), whose code isn't stepped, may synchronise between
     * threads ({@code ordering=SYNCHRONISED}). A class not {@link #reviewed} may. An array has no code of its own.
     */
    public boolean callSynchronises(String className) {
        return !className.startsWith("[") && !Boolean.FALSE.equals(classes.get(CALL_SYNCHRONISES, className));
    }

    /** Whether the table says what a call into a JDK class does ({@code sync} or {@code no-sync}); an array's, yes. */
    public boolean reviewed(String className) {
        return className.startsWith("[") || classes.get(CALL_SYNCHRONISES, className) != null;
    }

    /** Whether no call changes an object of a JDK class (binary or internal name): its concurrent use is no race. */
    public boolean immutable(String className) {
        return classes.is(IMMUTABLE, className);
    }

    /** Whether reads of a copy's object's fields are ordered after the load that gave it (its surrogate name). */
    boolean ordersDependencies(String definedName) {
        return definedName.startsWith(Scope.SURROGATE) && classes.is(ORDERS_DEPENDENCIES, definedName);
    }

    /**
     * Where each JDK class runs and how, before a scenario's own rules: java.util's group copied, with its steps, over
     * the class lines; with the common pool inside, its helpers copied too ({@link JdkScopes#WITH_COMMON_POOL}).
     */
    ScopeTable builtIn(boolean commonPoolInside) {
        return commonPoolInside ? builtInWithPool : builtIn;
    }

    /** How a class of the host's (binary or internal name) is treated under this table, the same for every program. */
    ClassView hostView(String className) {
        return hostViews.of(className.replace('.', '/'));
    }

    /** The class lines' scoped settings: for tests that compare with the old tables. */
    ScopeTable classes() {
        return classes;
    }

    @Override
    public String toString() {
        return name;
    }
}
