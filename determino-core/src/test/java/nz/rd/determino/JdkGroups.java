package nz.rd.determino;

import nz.rd.determino.internal.scope.JdkScopes;

/**
 * The groups of JDK classes that {@code jdkConcurrency()}, {@code racyJdkCollections()} and {@code racyJdkText()} once
 * brought inside, for tests: {@code treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY)}. The maximal edition brings
 * all three inside ({@link Edition#jdkUnderTest}).
 */
public final class JdkGroups {
    private JdkGroups() {}

    /** {@code s} with every class its edition brings inside left out: the JDK's own, as a class no edition knows is. */
    public static Scenario outside(Scenario s) {
        return outsideBut(s, "none");
    }

    /** {@link #outside}, but the class {@code inside} names, or every one of the package it names ({@code a.b.**}), which is inside. */
    static Scenario outsideBut(Scenario s, String inside) {
        String prefix = inside.endsWith("**") ? inside.substring(0, inside.length() - 2) : null;
        for (String c : Edition.LATEST.jdkUnderTest()) {
            if (!c.equals(inside) && (prefix == null || !c.startsWith(prefix))) {
                s = s.with(Option.STEPS, c, Treatment.Steps.NONE);
            }
        }
        return s;
    }

    /** java.util.concurrent, its locks and atomics, and JDBC's API (which takes executors). */
    public static final String[] CONCURRENCY = nz.rd.determino.internal.edition.E2026_12.CONCURRENCY.toArray(String[]::new);

    /** The collections that aren't thread-safe. */
    public static final String[] RACY_COLLECTIONS = nz.rd.determino.internal.edition.E2026_12.RACY_COLLECTIONS.toArray(String[]::new);

    /** StringBuilder, its superclass, and SimpleDateFormat with its helper. */
    public static final String[] RACY_TEXT = nz.rd.determino.internal.edition.E2026_12.RACY_TEXT.toArray(String[]::new);
}
