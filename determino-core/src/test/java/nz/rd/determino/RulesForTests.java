package nz.rd.determino;

import nz.rd.determino.internal.sandbox.Rewriting;

/**
 * Rules built outside this package, for tests of the rewriter ({@code RewrittenBytesTest}): what a scenario's rules
 * make of a program's rewriting ({@link Rules#rewriteKey}).
 */
public final class RulesForTests {
    private Rules rules = Rules.NONE;

    /** No rules, under the minimal edition. */
    public static RulesForTests none() {
        return new RulesForTests();
    }

    /** With {@code option} {@code value} in the USER layer, for {@code scope}, or for the run (null). */
    public <T> RulesForTests with(Option<T> option, String scope, T value) {
        rules = rules.with(option, scope, value);
        return this;
    }

    /** With {@code option} {@code value} for the run. */
    public <T> RulesForTests with(Option<T> option, T value) {
        return with(option, null, value);
    }

    /** With the four rules of {@code treatment} for {@code scope} ({@link Sandbox#treat}). */
    public RulesForTests treat(Treatment treatment, String scope) {
        return with(Option.STATE, scope, treatment.state())
                .with(Option.STEPS, scope, treatment.steps())
                .with(Option.ORDERING, scope, treatment.ordering())
                .with(Option.CONCURRENT_USE, scope, treatment.concurrentUse());
    }

    /** With {@code treatment} for each of {@code scopes}, in order: {@code Sandbox.treat}. */
    public RulesForTests treat(Treatment treatment, java.util.List<String> scopes) {
        RulesForTests r = this;
        for (String scope : scopes) {
            r = r.treat(treatment, scope);
        }
        return r;
    }

    /** {@code base} as these rules rewrite it. */
    public Rewriting rewriteKey(Rewriting base) {
        return rules.rewriteKey(base);
    }

    /** What these rules rewrite, from nothing extra. */
    public Rewriting rewriteKey() {
        return rewriteKey(Rewriting.NONE);
    }
}
