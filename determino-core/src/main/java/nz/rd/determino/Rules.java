package nz.rd.determino;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import nz.rd.determino.internal.sandbox.Program;
import nz.rd.determino.internal.sandbox.Rewriting;
import nz.rd.determino.internal.scope.JdkScopes;
import nz.rd.determino.internal.scope.Scope;
import nz.rd.determino.internal.scope.Scoped;

/**
 * What a run is, as rules: each gives one {@link Option} a value, for the whole run or for the classes a scope names,
 * in one of three layers ({@link Layer}). One question has one answer here, with one ranking ({@link Rule#RANK}): the
 * value of an option at a class.
 *
 * <ul>
 *   <li>The USER layer is what the scenario set: by the option's own method, by name, from an annotation or the CLI.
 *       Giving an option again for an equal scope (or again for the run) replaces the earlier rule and moves it last.
 *   <li>The EDITION layer is the dated edition's ({@link Edition}): its default model, its depths, and the options
 *       its table has on under the model, less those the model or the USER layer makes refused ({@link #editionOn}).
 *   <li>The BUILT_IN layer is each option's own default, which the option works out ({@link Option}): off, on, or
 *       following the compiler layer.
 * </ul>
 *
 * <p>The memory model is the run value of {@link Option#MEMORY_MODEL}: the USER one if given, else the edition's. Its
 * scopes (SEQUENTIAL fields) are rules of the same option.
 *
 * <p>Immutable. A changed copy is made by each {@code with...} method.
 */
final class Rules {
    /** Where a rule comes from, lowest first. */
    enum Layer {
        /** Each option's own default. */
        BUILT_IN,
        /** The dated edition's ({@link Edition}). */
        EDITION,
        /** The scenario's own. */
        USER
    }

    /**
     * {@code option} is {@code value} for the classes {@code scope} names, or for the run ({@code scope} null), in
     * {@code layer}.
     */
    record Rule(Option<?> option, Scope scope, Object value, Layer layer) {
        Rule {
            Objects.requireNonNull(option);
            Objects.requireNonNull(value);
            Objects.requireNonNull(layer);
        }

        /**
         * Among the rules that match one class: a pattern beats a run value, then the higher layer wins, then the
         * closer scope ({@link Scope#compareTo}). Highest last.
         */
        static final Comparator<Rule> RANK = Comparator.comparing((Rule r) -> r.scope != null)
                .thenComparing(Rule::layer)
                .thenComparing(Rule::scope, Comparator.nullsFirst(Comparator.naturalOrder()));

        /** Whether it is for the whole run. */
        boolean run() {
            return scope == null;
        }

        /** Whether it applies to the class {@code className} (binary name): a run rule applies to every class. */
        boolean matches(String className) {
            return scope == null || scope.matchesClass(className);
        }

        /** As text: {@code hoistedReads(com.acme.**)=false}, {@code processors=4}. */
        String text() {
            return option.text() + (scope == null ? "" : "(" + scope + ")") + "=" + value;
        }

        @Override
        public String toString() {
            return text() + " [" + layer + "]";
        }
    }

    /** No rules, under the minimal edition: what {@link Settings#defaults()} starts from. */
    static final Rules NONE = new Rules(Edition.E2026_12_MINIMAL, List.of(), null);

    /** The EDITION layer's source. */
    private final Edition edition;
    /** Every rule given, in each layer in the order given (USER, and any given explicitly in another layer). */
    private final List<Rule> rules;
    /** A test's own JDK table in place of the edition's ({@link #jdkTable(JdkTable)}), or null. */
    private final nz.rd.determino.internal.sandbox.JdkTable table;
    /** {@link #editionOn()}, once worked out. */
    private Set<Option<?>> editionOn;

    private Rules(Edition edition, List<Rule> rules, nz.rd.determino.internal.sandbox.JdkTable table) {
        this.edition = Objects.requireNonNull(edition);
        this.rules = List.copyOf(rules);
        this.table = table;
    }

    /** The JDK table the program is rewritten under: the edition's ({@link Edition#jdkTable}), unless a test gave one. */
    nz.rd.determino.internal.sandbox.JdkTable jdkTable() {
        return table != null ? table : edition.jdkTable();
    }

    /**
     * The same rules under another JDK table than the edition's: for a test's own edition, which differs from a dated
     * one only in its table ({@code EditionTest}). Null: the edition's again.
     */
    Rules jdkTable(nz.rd.determino.internal.sandbox.JdkTable t) {
        return new Rules(edition, rules, t);
    }

    // The edition and the model.

    /** The edition: the source of the EDITION layer. */
    Edition edition() {
        return edition;
    }

    /** The same rules over another edition's layer. */
    Rules edition(Edition e) {
        return e == edition ? this : new Rules(e, rules, table);
    }

    /** The memory model in force: the USER layer's, else the edition's ({@link Edition#defaultModel()}). */
    MemoryModel model() {
        Object m = user(Option.MEMORY_MODEL);
        return m != null ? (MemoryModel) m : edition.defaultModel();
    }

    /** Whether the USER layer gives the memory model: it then stays whatever edition is set. */
    boolean modelGiven() {
        return user(Option.MEMORY_MODEL) != null;
    }

    /** With the memory model {@code m} in the USER layer. */
    Rules model(MemoryModel m) {
        return with(Option.MEMORY_MODEL, null, Objects.requireNonNull(m));
    }

    // Changing rules.

    /**
     * With {@code rule}: an earlier rule of the same option, layer and scope (or the run) is replaced, and the new one
     * goes last.
     */
    Rules with(Rule rule) {
        List<Rule> all = new ArrayList<>(rules.size() + 1);
        for (Rule r : rules) {
            if (!(r.option == rule.option && r.layer == rule.layer && Objects.equals(r.scope, rule.scope))) {
                all.add(r);
            }
        }
        if (rule.option == Option.MEMORY_MODEL && rule.run() && rule.layer == Layer.USER) {
            all.add(0, rule); // The run's model first, whenever given: rules equal whatever the order of the calls.
        } else {
            all.add(rule);
        }
        return new Rules(edition, all, table);
    }

    /** With {@code option} {@code value} in the USER layer, for {@code scope} (trimmed and parsed), or the run (null). */
    Rules with(Option<?> option, String scope, Object value) {
        return with(new Rule(option, scope == null ? null : Scope.parse(scope.trim()), value, Layer.USER));
    }

    /** Without the USER layer's run value of {@code option}; its scopes stay. */
    Rules unset(Option<?> option) {
        return without(r -> r.option == option && r.layer == Layer.USER && r.run());
    }

    /** Without the USER layer's scopes of {@code option}; its run value stays. */
    Rules unscoped(Option<?> option) {
        return without(r -> r.option == option && r.layer == Layer.USER && !r.run());
    }

    /** Without any USER rule of {@code option}: as if never given. */
    Rules reset(Option<?> option) {
        return without(r -> r.option == option && r.layer == Layer.USER);
    }

    private Rules without(java.util.function.Predicate<Rule> gone) {
        List<Rule> kept = rules.stream().filter(gone.negate()).toList();
        return kept.size() == rules.size() ? this : new Rules(edition, kept, table);
    }

    // Reading rules.

    /** Every rule given, in order. */
    List<Rule> rules() {
        return rules;
    }

    /** The USER layer's run value of {@code option}, or null if it gives none. */
    Object user(Option<?> option) {
        for (Rule r : rules) {
            if (r.option == option && r.layer == Layer.USER && r.run()) {
                return r.value;
            }
        }
        return null;
    }

    /** The USER layer's scopes of {@code option}, in the order given. */
    List<Rule> userScopes(Option<?> option) {
        List<Rule> out = new ArrayList<>();
        for (Rule r : rules) {
            if (r.option == option && r.layer == Layer.USER && !r.run()) {
                out.add(r);
            }
        }
        return out;
    }

    /** Whether the USER layer gives some option a scope. */
    boolean anyUserScopes(java.util.function.Predicate<Option<?>> of) {
        return rules.stream().anyMatch(r -> r.layer == Layer.USER && !r.run() && of.test(r.option));
    }

    /**
     * The USER layer's rules of an on/off {@code option} as one {@link Scoped} value: the run value as its root
     * ({@code withRoot}), and its scopes in order.
     */
    Scoped<Boolean> scoped(Option<?> option, boolean withRoot) {
        Scoped<Boolean> s = Scoped.none();
        if (withRoot && user(option) instanceof Boolean root) {
            s = s.root(root);
        }
        for (Rule r : userScopes(option)) {
            s = s.with(r.scope.toString(), (Boolean) r.value);
        }
        return s;
    }

    /** The value of the USER layer's closest {@code steps} pattern naming {@code className}, or null: later wins ties. */
    private Object userStepsFor(String className) {
        Rule best = null;
        for (Rule t : rules) {
            if (t.layer == Layer.USER
                    && t.option == Option.STEPS
                    && t.scope != null
                    && t.scope.matchesClass(className)
                    && (best == null || t.scope.compareTo(best.scope) >= 0)) {
                best = t;
            }
        }
        return best == null ? null : best.value;
    }

    /**
     * The rules, with those that bring java.util inside as a whole ({@code java.util.*}, {@code java.util.**}) given for each
     * class that can be ({@link JdkScopes#broughtInside}). They come first: a rule that names one of the classes itself wins.
     */
    private List<Rule> broughtInside() {
        List<Rule> whole = new ArrayList<>();
        List<Rule> others = new ArrayList<>();
        for (Rule t : rules) {
            if (t.layer == Layer.USER && t.option.treatment() && t.scope != null) {
                String scope = t.scope.toString();
                List<String> each = JdkScopes.broughtInside(scope);
                if (!each.equals(List.of(scope)) && inside(t.scope)) {
                    for (String c : each) {
                        whole.add(new Rule(t.option, Scope.parse(c), t.value, t.layer));
                    }
                    continue;
                }
            }
            others.add(t);
        }
        whole.addAll(others);
        return whole;
    }

    /** Whether the last {@code steps} the USER layer gives this very scope is INSIDE. */
    private boolean inside(Scope scope) {
        Object last = null;
        for (Rule t : rules) {
            if (t.layer == Layer.USER && t.option == Option.STEPS && scope.equals(t.scope)) {
                last = t.value;
            }
        }
        return last == Treatment.Steps.INSIDE;
    }

    /**
     * {@code base} with what these rules decide of a program's rewriting: the JDK classes inside (the edition's, then the
     * scopes of JDK classes the USER layer gives {@code steps=INSIDE}), the USER layer's treatment rules,
     * and the settings per scope read as classes are rewritten. The {@code Program}'s key: equal keys, equal classes.
     */
    Rewriting rewriteKey(Rewriting base) {
        // The JDK classes copied: the edition's, less those whose USER closest steps pattern is NONE (the host's
        // class),
        // then the scopes of JDK classes the USER layer gives steps=INSIDE, in the order given (NONE given later takes
        // a
        // scope out).
        List<String> inside = new ArrayList<>();
        for (String e : edition.jdkUnderTest()) {
            Object v =
                    userStepsFor(nz.rd.determino.internal.scope.Scope.parse(e).named());
            if (v != Treatment.Steps.NONE) {
                inside.add(e);
            }
        }
        List<Rule> rules = broughtInside();
        for (Rule t : rules) {
            if (t.layer == Layer.USER
                    && t.option == Option.STEPS
                    && t.scope != null
                    && Program.namesJdkClasses(t.scope)) {
                String scope = t.scope.toString();
                if (t.value == Treatment.Steps.INSIDE) {
                    if (!inside.contains(scope)) {
                        inside.add(scope);
                    }
                } else if (t.value == Treatment.Steps.NONE) {
                    inside.remove(scope);
                }
            }
        }
        Rewriting r = base.withSurrogates(inside).withJdk(jdkTable());
        List<Rewriting.TreatmentRule> treatments = new ArrayList<>();
        for (Rule t : rules) {
            if (t.layer == Layer.USER && t.option.treatment()) {
                treatments.add(new Rewriting.TreatmentRule(t.option, t.scope, (Enum<?>) t.value));
            }
        }
        r = r.withTreatments(treatments);
        for (Option<?> w : Option.values()) {
            if (w.rooted() && w.phase() == Option.Phase.REWRITE) {
                r = r.withScoped(w, scoped(w, true));
            }
        }
        // The memory model's scopes: SEQUENTIAL fields where a scope says so, the run's model (false) where a closer
        // one
        // undoes it. The run value is read as a run is made, so it isn't part of the key.
        Scoped<Boolean> sequential = Scoped.none();
        for (Rule m : userScopes(Option.MEMORY_MODEL)) {
            sequential = sequential.with(m.scope.toString(), m.value == MemoryModel.SEQUENTIAL);
        }
        return r.withScoped(Option.MEMORY_MODEL, sequential);
    }

    /**
     * The EDITION layer's run value of {@code option}, or null if it gives none: its depths, and true for the on/off
     * options it has on ({@link #editionOn}).
     */
    Object edition(Option<?> option) {
        if (option == Option.HISTORY_DEPTH) {
            return edition.historyDepth();
        }
        if (option == Option.LOOP_DEPTH_LIMIT) {
            return edition.loopDepthLimit();
        }
        if (option == Option.LOOP_CARRIED_LIMIT) {
            return edition.loopCarriedLimit();
        }
        if (option.phase() == Option.Phase.REWRITE) { // Every model takes them: as the table has them.
            return edition.options(model()).contains(option) ? Boolean.TRUE : null;
        }
        return editionOn().contains(option) ? Boolean.TRUE : null;
    }

    /** The run value of {@code option}: the USER layer's, else the EDITION layer's, else null (the option's own default). */
    Object run(Option<?> option) {
        Object v = user(option);
        return v != null ? v : edition(option);
    }

    /**
     * The rule that decides {@code option} at the class {@code className} (binary or internal name; a JDK copy by the
     * JDK class's own name) among those that name it by a scope, by {@link Rule#RANK}; null if no scope names it.
     */
    Rule scopeAt(Option<?> option, String className) {
        String n = className.replace('/', '.');
        Rule best = null;
        for (Rule r : rules) {
            if (r.option == option && !r.run() && r.matches(n) && (best == null || Rule.RANK.compare(r, best) > 0)) {
                best = r;
            }
        }
        return best;
    }

    /**
     * The options the edition gives here: each its table has on under the model that these rules, with the table's
     * others on and the USER layer's as given, don't refuse (a part of the compiler layer, with the layer given off).
     * A USER rule may give one of them too (it is as given): this is what the edition gives, for
     * {@link Sandbox#describe()} to compare against. Empty for {@link Edition#E2026_12_MINIMAL}. Worked out once.
     */
    Set<Option<?>> editionOn() {
        Set<Option<?>> a = editionOn;
        if (a == null) {
            a = resolveEdition();
            editionOn = a;
        }
        return a;
    }

    private Set<Option<?>> resolveEdition() {
        Set<Option<?>> table = edition.options(model());
        if (table.isEmpty()) {
            return Set.of();
        }
        Set<Option<?>> on = new java.util.LinkedHashSet<>(table);
        while (true) { // One refused may make another refused (the compiler layer and load buffering under x86_64).
            Rules t = new Rules(Edition.E2026_12_MINIMAL, List.of(), null).model(model());
            for (Option<?> w : on) {
                if (w.onOff()) {
                    t = t.with(w, null, true);
                }
            }
            for (Rule r : rules) {
                if (r.layer == Layer.USER) { // As given, over the table's.
                    t = t.with(r);
                }
            }
            Settings under = Settings.of(t);
            Set<Option<?>> kept = new java.util.LinkedHashSet<>();
            for (Option<?> w : on) {
                if (w.phase() == Option.Phase.REWRITE // Read as classes are rewritten: every model takes them.
                        || !w.onOff()
                        || w.refusal(null, under) == null) {
                    kept.add(w);
                }
            }
            if (kept.equals(on)) {
                return Collections.unmodifiableSet(kept);
            }
            on = kept;
        }
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Rules r && r.edition == edition && r.table == table && r.rules.equals(rules);
    }

    @Override
    public int hashCode() {
        return Objects.hash(edition, rules);
    }

    @Override
    public String toString() {
        return model() + " " + edition.text() + " " + rules;
    }
}
