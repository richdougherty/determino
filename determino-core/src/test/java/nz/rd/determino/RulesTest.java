package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import nz.rd.determino.Rules.Layer;
import nz.rd.determino.Rules.Rule;
import nz.rd.determino.internal.sandbox.Rewriting;
import nz.rd.determino.internal.scope.JdkScopes;
import nz.rd.determino.internal.scope.Scope;
import nz.rd.determino.internal.scope.Scoped;
import org.junit.jupiter.api.Test;

/**
 * {@link Rules}: one ranking for every rule that names a class ({@link Rule#RANK}): a pattern beats a run value, then
 * the higher layer, then the closer scope; and giving a rule again replaces it.
 */
class RulesTest {
    private static final Option O = Option.HOISTED_READS;

    private static Rule rule(String scope, boolean value, Layer layer) {
        return new Rule(O, scope == null ? null : Scope.parse(scope), value, layer);
    }

    private static Boolean at(Rules r, String className) {
        Rule w = r.scopeAt(O, className);
        return w == null ? null : (Boolean) w.value();
    }

    @Test
    void theClosestScopeWins() {
        Rules r = Rules.NONE.with(O, "com.acme.**", false).with(O, "com.acme.cache.**", true);
        assertEquals(true, at(r, "com.acme.cache.Cache"));
        assertEquals(false, at(r, "com.acme.Service"));
        assertNull(at(r, "org.lib.Thing"), "no scope names it: the run value decides");
        // The same, given the other way round: the order of the calls doesn't matter between distinct scopes.
        Rules other = Rules.NONE.with(O, "com.acme.cache.**", true).with(O, "com.acme.**", false);
        assertEquals(true, at(other, "com.acme.cache.Cache"));
    }

    @Test
    void givingAScopeAgainReplacesItAndMovesItLast() {
        Rules r = Rules.NONE.with(O, "com.acme.**", false).with(O, "org.lib.*", true).with(O, "com.acme.**", true);
        assertEquals(true, at(r, "com.acme.Service"));
        assertEquals(
                List.of("org.lib.*", "com.acme.**"),
                r.userScopes(O).stream().map(x -> x.scope().toString()).toList());
        assertEquals(3, r.with(O, null, true).with(O, null, false).rules().size(), "one run value");
        assertEquals(false, r.with(O, null, true).with(O, null, false).user(O));
    }

    @Test
    void aPatternBeatsARunValue() {
        Rule run = rule(null, true, Layer.USER);
        Rule pattern = rule("com.acme.**", false, Layer.BUILT_IN);
        assertTrue(Rule.RANK.compare(pattern, run) > 0, "a BUILT_IN pattern over a USER run value");
    }

    @Test
    void thenTheUserLayerBeatsTheEditionsWhateverItsScope() {
        Rules r = Rules.NONE
                .with(rule("java.util.concurrent.ConcurrentHashMap", true, Layer.EDITION))
                .with(rule("java.util.concurrent.*", false, Layer.USER));
        assertEquals(false, at(r, "java.util.concurrent.ConcurrentHashMap"), "USER over EDITION, closer or not");
        assertEquals(false, at(r, "java.util.concurrent.ConcurrentHashMap$Node"));
        Rules e = Rules.NONE
                .with(rule("java.util.concurrent.ConcurrentHashMap", true, Layer.EDITION))
                .with(rule("java.util.concurrent.*", false, Layer.EDITION));
        assertEquals(true, at(e, "java.util.concurrent.ConcurrentHashMap"), "within a layer, the closer");
    }

    @Test
    void theRunValueIsTheUsersElseTheEditions() {
        Rules typical = Rules.NONE.edition(Edition.E2026_12_TYPICAL);
        assertEquals(MemoryModel.X86_64, typical.model());
        assertFalse(typical.modelGiven());
        assertEquals(true, typical.run(O));
        assertEquals(false, typical.with(O, null, false).run(O));
        assertNull(Rules.NONE.run(O), "the minimal edition: the option's own default");
        assertEquals(32, typical.run(Option.HISTORY_DEPTH));
        assertEquals(8, typical.with(Option.HISTORY_DEPTH, null, 8).run(Option.HISTORY_DEPTH));
        // A model given stays whatever edition comes after.
        Rules arm = Rules.NONE.model(MemoryModel.ARM64).edition(Edition.E2026_12_TYPICAL);
        assertEquals(MemoryModel.ARM64, arm.model());
        assertTrue(arm.modelGiven());
    }

    /** The edition's options the USER layer makes refused aren't the edition's: the compiler layer given off. */
    @Test
    void anEditionOptionThatTheUserLayerRefusesIsDropped() {
        Rules typical = Rules.NONE.edition(Edition.E2026_12_TYPICAL);
        assertTrue(typical.editionOn().contains(Option.STORE_SCHEDULING));
        Rules noLayer = typical.with(Option.COMPILER_REORDERINGS, null, false);
        assertFalse(noLayer.editionOn().contains(Option.STORE_SCHEDULING));
        assertFalse(noLayer.editionOn().contains(Option.LOAD_BUFFERING), "x86_64 buffers no load without the layer");
        assertTrue(noLayer.editionOn().contains(Option.HOISTED_READS), "it stands alone");
    }

    /**
     * What the rules make of a program's rewriting ({@link Rules#rewriteKey}): the JDK classes given by hand, then each
     * set whose run value is on (the USER layer's, else the edition's), and the settings per scope read as classes are
     * rewritten.
     */
    @Test
    void theRewriteKeyIsTheJdkClassesInsideAndTheScopes() {
        Rewriting none = Rewriting.NONE;
        // What the edition brings inside by itself, left out here one by one.
        assertTrue(Rules.NONE.rewriteKey(none).surrogates().contains("java.util.concurrent.CountDownLatch"));
        Rules empty = Rules.NONE;
        for (String c : Edition.LATEST.jdkUnderTest()) {
            empty = empty.with(Option.STEPS, c, Treatment.Steps.NONE);
        }
        assertEquals(List.of(), empty.rewriteKey(none).surrogates());
        Rules byHand = empty.with(Option.STEPS, "java.util.HashMap", Treatment.Steps.INSIDE);
        assertEquals(List.of("java.util.HashMap"), byHand.rewriteKey(none).surrogates());
        Rules set = byHand;
        for (String c : nz.rd.determino.internal.edition.E2026_12.CONCURRENCY) {
            set = set.with(Option.STEPS, c, Treatment.Steps.INSIDE);
        }
        List<String> both = new java.util.ArrayList<>(List.of("java.util.HashMap"));
        both.addAll(nz.rd.determino.internal.edition.E2026_12.CONCURRENCY);
        assertEquals(java.util.Set.copyOf(both), java.util.Set.copyOf(set.rewriteKey(none).surrogates()));
        // steps=NONE given later takes a scope out; a program class's rule copies nothing.
        assertEquals(java.util.Set.copyOf(nz.rd.determino.internal.edition.E2026_12.CONCURRENCY), java.util.Set.copyOf(set.with(Option.STEPS, "java.util.HashMap", Treatment.Steps.NONE).rewriteKey(none).surrogates()));
        assertEquals(List.of(), empty.with(Option.STEPS, "com.acme.**", Treatment.Steps.INSIDE).rewriteKey(none).surrogates());
        // The maximal edition brings its three groups in, less what the USER layer's closest steps pattern says NONE.
        Rules maximal = Rules.NONE.edition(Edition.E2026_12_MAXIMAL);
        assertTrue(maximal.rewriteKey(none).surrogates().containsAll(nz.rd.determino.internal.edition.E2026_12.RACY_TEXT));
        Rules noText = maximal.with(Option.STEPS, "java.lang.**", Treatment.Steps.NONE).with(Option.STEPS, "java.text.**", Treatment.Steps.NONE);
        assertFalse(noText.rewriteKey(none).surrogates().contains("java.lang.StringBuilder"));
        assertFalse(noText.rewriteKey(none).surrogates().contains("java.text.SimpleDateFormat"));
        assertTrue(noText.rewriteKey(none).surrogates().containsAll(nz.rd.determino.internal.edition.E2026_12.CONCURRENCY));
        // A closer INSIDE keeps one in.
        Rules keepBuilder = noText.with(Option.STEPS, "java.lang.StringBuilder", Treatment.Steps.INSIDE);
        assertTrue(keepBuilder.rewriteKey(none).surrogates().contains("java.lang.StringBuilder"));
        // A setting per scope, its run value then its scopes.
        Rules pending = Rules.NONE.with(Option.PENDING_LOADS, null, true).with(Option.PENDING_LOADS, "com.acme.**", false);
        assertEquals(
                Scoped.<Boolean>none().root(true).with("com.acme.**", false),
                pending.rewriteKey(none).pendingLoads());
    }

    /** The typed {@code with} is the option's own method: by a run value, or by a scope. */
    @Test
    void theTypedWithIsTheOptionsOwnMethod() {
        Scenario s = Scenario.of(examples.litmus.Litmus.class, "MP").edition(Edition.E2026_12_MINIMAL);
        assertEquals(s.processors(4).describe(), s.with(Option.PROCESSORS, 4).describe());
        assertEquals(s.hoistedReads(false).describe(), s.with(Option.HOISTED_READS, false).describe());
        assertEquals(
                s.memoryModel("com.acme.**", MemoryModel.SEQUENTIAL).describe(),
                s.with(Option.MEMORY_MODEL, "com.acme.**", MemoryModel.SEQUENTIAL).describe());
        assertEquals(s.memoryModel(MemoryModel.ARM64).describe(), s.with(Option.MEMORY_MODEL, MemoryModel.ARM64).describe());
        assertEquals(s.stepLimit(5000).describe(), s.with(Option.STEP_LIMIT, 5000L).describe());
    }
}
