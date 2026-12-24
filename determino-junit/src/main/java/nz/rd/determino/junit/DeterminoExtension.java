package nz.rd.determino.junit;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import nz.rd.determino.Edition;
import nz.rd.determino.Fault;
import nz.rd.determino.Option;
import nz.rd.determino.Scenario;
import nz.rd.determino.internal.settings.Domain;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.InvocationInterceptor;
import org.junit.jupiter.api.extension.ReflectiveInvocationContext;
import org.junit.jupiter.api.extension.TestInstanceFactoryContext;
import org.junit.jupiter.api.extension.TestInstancePreConstructCallback;
import org.junit.platform.commons.support.AnnotationSupport;
import org.junit.platform.commons.support.HierarchyTraversalMode;

/**
 * Runs a {@link DeterminoTest} method inside the sandbox in place of JUnit's own call: the scenario its annotations
 * describe, checked by {@link Determino#check(Scenario, Determino.Runs)}. The system properties
 * {@value Determino#SEEDS}, {@value Determino#SEED} and {@value Determino#REPLAY} apply (see {@link Determino}).
 *
 * <p>A test the sandbox can't run as written fails with determino's own reason, before JUnit resolves its parameters
 * or makes an instance of its class: {@link #instantiable}, as a {@link TestInstancePreConstructCallback}, and
 * {@link #supported}, as an {@link ExecutionCondition}.
 */
public final class DeterminoExtension
        implements InvocationInterceptor, ExecutionCondition, TestInstancePreConstructCallback {
    /** The default of {@link DeterminoTest#faultProbability} and {@link DeterminoSettings#faultProbability}. */
    private static final double DEFAULT_FAULT_PROBABILITY = 0.01;
    /** The default of {@link DeterminoTest#faultThreads} and {@link DeterminoSettings#faultThreads}. */
    private static final String ANY_THREAD = "*";

    @Override
    public void interceptTestMethod(
            Invocation<Void> invocation, ReflectiveInvocationContext<Method> call, ExtensionContext context)
            throws Throwable {
        invocation.skip(); // The host's instance and call are JUnit's; the test runs in the sandbox instead.
        Method m = call.getExecutable();
        DeterminoTest t = m.getAnnotation(DeterminoTest.class);
        if (t == null) {
            throw new IllegalStateException(m + ": DeterminoExtension runs only @DeterminoTest methods");
        }
        Class<?> testClass = context.getRequiredTestClass();
        supported(m, testClass);
        Determino.check(scenario(m, testClass), runs(t));
    }

    /**
     * Before Jupiter resolves a {@link DeterminoTest} method's parameters or makes an instance of its class: a test
     * of the wrong shape fails with what is wrong and what to do ({@link #supported}), not with JUnit's "No
     * ParameterResolver registered for parameter [int arg0]", which points at parameter resolvers.
     */
    @Override
    public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
        context.getTestMethod()
                .filter(m -> m.isAnnotationPresent(DeterminoTest.class))
                .ifPresent(m -> supported(m, context.getRequiredTestClass()));
        return ConditionEvaluationResult.enabled("@DeterminoTest runs in the sandbox");
    }

    /**
     * Before Jupiter resolves the constructor's parameters and makes an instance of a {@link DeterminoTest}'s class:
     * a class the sandbox can't make its own instance of fails with determino's reason ({@link #instantiable}), not
     * with JUnit's "No ParameterResolver registered for parameter [int arg0] in constructor", and not with a
     * constructor that takes JUnit's {@code TestInfo} running on the host's instance only.
     */
    @Override
    public void preConstructTestInstance(TestInstanceFactoryContext factory, ExtensionContext context) {
        boolean determino = context.getTestMethod()
                .map(m -> m.isAnnotationPresent(DeterminoTest.class))
                .orElseGet(() -> !AnnotationSupport.findAnnotatedMethods(
                                factory.getTestClass(), DeterminoTest.class, HierarchyTraversalMode.TOP_DOWN)
                        .isEmpty());
        if (determino) {
            instantiable(factory.getTestClass().getName() + ": ", factory.getTestClass());
        }
    }

    /**
     * A {@code @RepeatedTest} or {@code @ParameterizedTest} that is a {@link DeterminoTest} too: refused. Its body would
     * run on the host, outside the sandbox, and pass on that.
     */
    @Override
    public void interceptTestTemplateMethod(
            Invocation<Void> invocation, ReflectiveInvocationContext<Method> call, ExtensionContext context)
            throws Throwable {
        Method m = call.getExecutable();
        if (m.isAnnotationPresent(DeterminoTest.class)) {
            invocation.skip();
            throw new IllegalStateException(context.getRequiredTestClass().getName() + "." + m.getName()
                    + ": a @DeterminoTest can't be a @RepeatedTest or a @ParameterizedTest too, which would run it outside"
                    + " the sandbox; for more runs, give explore or seeds");
        }
        invocation.proceed();
    }

    /** The runs {@code t} asks for. */
    static Determino.Runs runs(DeterminoTest t) {
        if (t.explore() < -1) {
            throw new IllegalStateException("explore = " + t.explore() + ": a bound can't be negative (-1, the default, is no search)");
        }
        Determino.Runs runs = Determino.Runs.few();
        runs = t.explore() >= 0 ? runs.explore(t.explore()) : runs;
        runs = t.maxTime().isEmpty() ? runs : runs.maxTime(duration("maxTime", t.maxTime()));
        runs = runs.maxRuns(t.maxRuns()).threads(t.threads()).seed(t.seed()).pct(t.pct());
        runs = t.seeds() == Determino.UNSAID ? runs : runs.seeds(t.seeds());
        // With replay, the runs keep what else the test names: the check warns that it isn't run (once, there).
        runs = t.replay().isEmpty() ? runs : runs.replaying(t.replay());
        return runs.others(others(t));
    }

    private static java.time.Duration duration(String element, String text) {
        try {
            return Domain.DURATION.parse(text);
        } catch (RuntimeException e) {
            throw new IllegalStateException(element + " = \"" + text + "\": " + e.getMessage(), e);
        }
    }

    /** The elements that say which runs to make, and the edition, which a schedule records: a replay needs none of them. */
    private static final java.util.Set<String> NOT_FOR_A_REPLAY =
            java.util.Set.of("replay", "explore", "maxRuns", "maxTime", "threads", "seeds", "seed", "pct", "edition");

    /** The other elements {@code t} gives, as source, each followed by a comma: a schedule replays only under them. */
    static String others(DeterminoTest t) {
        StringBuilder source = new StringBuilder();
        Method[] elements = DeterminoTest.class.getDeclaredMethods();
        Arrays.sort(elements, java.util.Comparator.comparing(Method::getName)); // Theirs differs between JVMs.
        for (Method element : elements) {
            try {
                Object value = element.invoke(t);
                if (!NOT_FOR_A_REPLAY.contains(element.getName())
                        && !java.util.Objects.deepEquals(value, element.getDefaultValue())) {
                    source.append(element.getName()).append(" = ").append(source(value)).append(", ");
                }
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }
        return source.toString();
    }

    private static String source(Object value) {
        if (value.getClass().isArray()) {
            List<String> each = new ArrayList<>();
            for (int i = 0; i < java.lang.reflect.Array.getLength(value); i++) {
                each.add(source(java.lang.reflect.Array.get(value, i)));
            }
            return each.size() == 1 ? each.get(0) : "{" + String.join(", ", each) + "}";
        }
        return value instanceof String text
                ? "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
                : value instanceof Enum<?> e ? e.getDeclaringClass().getSimpleName() + "." + e.name() : String.valueOf(value);
    }

    /**
     * Fails, saying what to do, if the sandbox can't run {@code m} of {@code testClass} as written: it makes its own
     * instance of the class, with the no-argument constructor, and runs only the method.
     */
    static void supported(Method m, Class<?> testClass) {
        String where = testClass.getName() + "." + m.getName() + ": ";
        if (m.getParameterCount() != 0) {
            throw new IllegalStateException(
                    where + "a @DeterminoTest takes no parameters; make what it needs in its body");
        }
        if (m.getDeclaringClass().getName().startsWith("nz.rd.determino.")) {
            throw new IllegalStateException(
                    where + "a @DeterminoTest's class can't be in nz.rd.determino.*, which the sandbox runs as it is");
        }
        instantiable(where, testClass);
        List<String> lifecycle = new ArrayList<>();
        for (Class<? extends Annotation> a :
                List.of(BeforeAll.class, BeforeEach.class, AfterEach.class, AfterAll.class)) {
            for (Method l : AnnotationSupport.findAnnotatedMethods(testClass, a, HierarchyTraversalMode.TOP_DOWN)) {
                lifecycle.add(
                        "@" + a.getSimpleName() + " " + l.getDeclaringClass().getSimpleName() + "." + l.getName());
            }
        }
        if (!lifecycle.isEmpty()) {
            throw new IllegalStateException(
                    where + "a @DeterminoTest's class can't have JUnit lifecycle methods ("
                            + String.join(", ", lifecycle)
                            + "): they run outside the sandbox, on another instance, so the test wouldn't see what they set up. Do the"
                            + " setup and teardown in the test's body, or move the @DeterminoTest methods to a class of their own");
        }
    }

    /**
     * What the sandbox needs of a {@link DeterminoTest}'s class to make its own instance of it, with the
     * no-argument constructor, and run only the method. Checked for a test method, and for its class before Jupiter
     * makes an instance of it ({@link #preConstructTestInstance}): {@code where} names the method or the class.
     */
    static void instantiable(String where, Class<?> testClass) {
        if (testClass.getName().startsWith("nz.rd.determino.")) {
            throw new IllegalStateException(
                    where + "a @DeterminoTest's class can't be in nz.rd.determino.*, which the sandbox runs as it is");
        }
        if (testClass.getEnclosingClass() != null && !Modifier.isStatic(testClass.getModifiers())) {
            throw new IllegalStateException(
                    where + "a @DeterminoTest can't be in an inner (@Nested) class, whose instances need an"
                            + " enclosing one; make the class static, or a top-level class");
        }
        if (Modifier.isAbstract(testClass.getModifiers())) {
            throw new IllegalStateException(
                    where + "a @DeterminoTest's class can't be abstract; run it through a concrete subclass");
        }
        try {
            testClass.getDeclaredConstructor();
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(
                    where + "a @DeterminoTest's class needs a no-argument constructor, which the sandbox makes"
                            + " its instance with");
        }
    }

    /**
     * The {@link DeterminoSettings} that apply to {@code testClass}, the farthest first: those on its packages'
     * {@code package-info.java}, from the outermost package in, then its superclasses' from the farthest, then its own.
     */
    static List<DeterminoSettings> settings(Class<?> testClass) {
        List<DeterminoSettings> all = new ArrayList<>();
        String name = testClass.getPackageName();
        List<String> packages = new ArrayList<>();
        while (!name.isEmpty()) {
            packages.add(0, name);
            int dot = name.lastIndexOf('.');
            name = dot < 0 ? "" : name.substring(0, dot);
        }
        for (String p : packages) {
            try {
                // A package's annotations are on its package-info class, which nothing loads unless asked for; a
                // composed annotation of the user's stands for them there as on a class.
                AnnotationSupport.findAnnotation(
                                Class.forName(p + ".package-info", false, testClass.getClassLoader()),
                                DeterminoSettings.class)
                        .ifPresent(all::add);
            } catch (ClassNotFoundException | LinkageError e) {
                // No package-info there.
            }
        }
        List<Class<?>> classes = new ArrayList<>();
        for (Class<?> c = testClass; c != null && c != Object.class; c = c.getSuperclass()) {
            classes.add(0, c);
        }
        DeterminoSettings above = null;
        for (Class<?> c : classes) {
            DeterminoSettings here = AnnotationSupport.findAnnotation(c, DeterminoSettings.class).orElse(null);
            if (here != null && !here.equals(above)) { // Equal: the superclass's, inherited.
                all.add(here);
            }
            above = here;
        }
        return all;
    }

    /**
     * {@code m} as the build, its packages' and {@code testClass}'s {@link DeterminoSettings} and its own
     * {@link DeterminoTest} set it up: the nearest wins (the build's properties, under a package's settings, under
     * the class's, under the test's), and a {@link ScenarioCustomizer}'s calls win over them all.
     */
    static Scenario scenario(Method m, Class<?> testClass) {
        Scenario s = Scenario.of(
                testClass.getClassLoader(),
                testClass.getName(),
                m.getName()); // Not m's declaring class: an inherited test runs on the subclass.
        return settled(s, m.getName(), m.getAnnotation(DeterminoTest.class), testClass);
    }

    /** What {@link #settled} takes for a scenario that is no {@link DeterminoTest}'s: one that asks for nothing. */
    private static final class None {
        @DeterminoTest
        void test() {}

        static DeterminoTest annotation() {
            try {
                return None.class.getDeclaredMethod("test").getAnnotation(DeterminoTest.class);
            } catch (NoSuchMethodException e) {
                throw new AssertionError(e);
            }
        }
    }

    /** {@code s} with what the {@link DeterminoSettings} of {@code testClass}'s packages and class give it, and no test's own. */
    static Scenario settled(Scenario s, Class<?> testClass) {
        return settled(s, testClass.getSimpleName(), None.annotation(), testClass);
    }

    /** {@code s} as {@code testClass}'s {@link DeterminoSettings} and then {@code t}, the annotation of the test {@code name}, set it up. */
    private static Scenario settled(Scenario s, String name, DeterminoTest t, Class<?> testClass) {
        List<DeterminoSettings> settings = settings(testClass);
        // The edition, then the model: the scenario has the build's (-Ddetermino.edition, -Ddetermino.memoryModel).
        for (DeterminoSettings c : settings) {
            s = edition(s, testClass.getName(), c.edition());
        }
        s = edition(s, name, t.edition());
        if (t.memoryModel().length > 1) {
            throw new IllegalStateException(
                    name + ": memoryModel names " + t.memoryModel().length + " models; give one");
        }
        for (DeterminoSettings c : settings) {
            if (c.memoryModel().length > 1) {
                throw new IllegalStateException(
                        testClass.getName() + ": memoryModel names " + c.memoryModel().length + " models; give one");
            }
            if (c.memoryModel().length == 1) {
                s = s.memoryModel(c.memoryModel()[0]);
            }
        }
        if (t.memoryModel().length == 1) {
            s = s.memoryModel(t.memoryModel()[0]);
        }
        List<String> treat = new ArrayList<>();
        for (DeterminoSettings c : settings) {
            treat.addAll(Arrays.asList(c.treat()));
        }
        treat.addAll(Arrays.asList(t.treat()));
        for (String rule : treat) {
            try {
                s = Option.treat(s, rule);
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException(testClass.getName() + "." + name + ": treat = \"" + rule + "\": " + e.getMessage(), e);
            }
        }
        for (String loop : t.spinLoops()) {
            s = s.spinLoop(loop);
        }
        for (String loop : t.workingLoops()) {
            s = s.workingLoop(loop);
        }
        for (String loop : t.aggressiveSpins()) {
            s = s.aggressiveSpins(loop);
        }
        for (DeterminoSettings c : settings) {
            for (String loop : c.spinLoops()) {
                s = s.spinLoop(loop);
            }
            for (String loop : c.workingLoops()) {
                s = s.workingLoop(loop);
            }
            for (String loop : c.aggressiveSpins()) {
                s = s.aggressiveSpins(loop);
            }
            s = options(s, testClass.getName(), c.with(), c.without());
        }
        s = options(s, testClass.getName() + "." + name, t.with(), t.without());
        String limit = t.timeLimit();
        for (int i = settings.size() - 1; i >= 0 && limit.isEmpty(); i--) {
            limit = settings.get(i).timeLimit(); // Empty: the class's, else the nearest package's that gives one.
        }
        if (!limit.isEmpty() && !limit.equals("none")) {
            s = s.timeLimit(duration("timeLimit", limit));
        }
        faultsGiven(name, t.faults(), t.faultProbability(), t.faultThreads());
        for (DeterminoSettings c : settings) {
            faultsGiven(testClass.getName(), c.faults(), c.faultProbability(), c.faultThreads());
        }
        if (t.faults().length > 0) {
            s = faults(s, t.faults(), t.faultProbability(), t.faultThreads());
        } else {
            for (int i = settings.size() - 1; i >= 0; i--) {
                DeterminoSettings c = settings.get(i);
                if (c.faults().length > 0) {
                    s = faults(s, c.faults(), c.faultProbability(), c.faultThreads());
                    break;
                }
            }
        }
        for (DeterminoSettings c : settings) {
            s = customized(s, c.customizers());
        }
        return customized(s, t.customizers());
    }

    /** {@code s} with the edition {@code name} names ({@code Edition.named}: {@code "2026-12-typical"}, {@code "latest"}); as it is for {@code ""}. */
    private static Scenario edition(Scenario s, String where, String name) {
        if (name.isBlank()) {
            return s;
        }
        try {
            return s.edition(Edition.named(name));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(where + ": edition = \"" + name + "\": " + e.getMessage(), e);
        }
    }

    /** {@code s} with the options {@code with} names on (or set), then those {@code without} names off: {@link Option}'s names. */
    private static Scenario options(Scenario s, String where, String[] with, String[] without) {
        for (String o : with) {
            try {
                s = Option.with(s, o);
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException(where + ": with = \"" + o + "\": " + e.getMessage(), e);
            }
        }
        for (String o : without) {
            try {
                s = Option.without(s, o);
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException(where + ": without = \"" + o + "\": " + e.getMessage(), e);
            }
        }
        return s;
    }

    /** A probability or threads with no faults to apply them to is a mistake: say so rather than ignore them. */
    private static void faultsGiven(String where, Fault[] kinds, double probability, String threads) {
        if (kinds.length == 0 && (probability != DEFAULT_FAULT_PROBABILITY || !threads.equals(ANY_THREAD))) {
            throw new IllegalStateException(
                    where + ": faultProbability and faultThreads apply only with faults; name the faults"
                            + " too (a test's faults, faultProbability and faultThreads replace its class's together)");
        }
    }

    private static Scenario faults(Scenario s, Fault[] kinds, double probability, String threads) {
        return s.faults(probability, threads, kinds);
    }

    /** {@code s} as each of {@code customizers} changes it, in order. */
    private static Scenario customized(Scenario s, Class<? extends ScenarioCustomizer>[] customizers) {
        for (Class<? extends ScenarioCustomizer> c : customizers) {
            ScenarioCustomizer customizer;
            try {
                java.lang.reflect.Constructor<? extends ScenarioCustomizer> k = c.getDeclaredConstructor();
                k.setAccessible(true);
                customizer = k.newInstance();
            } catch (ReflectiveOperationException | RuntimeException e) {
                throw new IllegalStateException(
                        c.getName() + ": a ScenarioCustomizer needs a no-argument constructor"
                                + " (a top-level or static nested class)",
                        e);
            }
            s = java.util.Objects.requireNonNull(
                    customizer.customize(s), () -> c.getName() + ".customize returned null");
        }
        return s;
    }
}
