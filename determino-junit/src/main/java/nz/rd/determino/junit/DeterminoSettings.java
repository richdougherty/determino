package nz.rd.determino.junit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import nz.rd.determino.Fault;
import nz.rd.determino.MemoryModel;

/**
 * The sandbox every {@link DeterminoTest} of a class, or of a package, runs in: its edition and memory model, the
 * JDK classes inside, a time limit, the faults injected, and {@link ScenarioCustomizer}s for anything else. On a
 * class, subclasses inherit it, and one with its own adds to it or overrides it, setting by setting; on a package's {@code package-info.java}, it is for every test class in the package
 * and the packages under it. It may be put on an annotation of the user's own, which then stands for it.
 *
 * <p>The nearest wins: the build's properties ({@code -Ddetermino.edition}, {@code -Ddetermino.memoryModel}) are
 * under a package's settings (an outer package's under an inner one's), those under the class's (a superclass's under
 * a subclass's), and those under a
 * method's own {@link DeterminoTest} attributes, as each says. Calls in code (a {@link ScenarioCustomizer}) win over
 * them all.
 *
 * <pre>
 * &#64;DeterminoSettings(edition = "2026-12-typical", memoryModel = MemoryModel.ARM64)
 * class QueueTest {
 *     &#64;DeterminoTest(explore = 2) void offerThenPoll() { ... }
 *     &#64;DeterminoTest(memoryModel = MemoryModel.JMM, seeds = 100) void publication() { ... }
 * }
 * </pre>
 */
@Target({ElementType.TYPE, ElementType.PACKAGE, ElementType.ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
public @interface DeterminoSettings {
    /**
     * The edition, as {@code Scenario.edition}, by name ({@code nz.rd.determino.Edition.named}):
     * {@code "2026-12-typical"}, {@code "2026-12-minimal"}, {@code "2026-12-maximal"}, or {@code "latest"} for whatever
     * the release recommends. Empty (the default) for the nearest given further out: a package's, else the build's
     * ({@code -Ddetermino.edition=NAME}). {@link #with} and {@link #without} win over it.
     */
    String edition() default "";

    /**
     * The memory model, as {@code Scenario.memoryModel}: at most one. None (the default) for the nearest given
     * further out (a package's, else the build's {@code -Ddetermino.memoryModel=NAME}), else the edition's own
     * ({@code Edition.defaultModel()}).
     */
    MemoryModel[] memoryModel() default {};

    /**
     * Options by name ({@code nz.rd.determino.Option}): each on ({@code "hoistedReads"}, {@code "strictStalls"}),
     * or with a value ({@code "processors=4"}, {@code "loadBuffering=false"}), as {@code Option.with} takes it. A
     * name not in the table fails the test, listing them.
     */
    String[] with() default {};

    /** On/off options by name turned off ({@code "spinHeuristic"}, {@code "loadBuffering"}), after {@link #with}. */
    String[] without() default {};

    /**
     * Classes treated as a preset, each {@code scope=PRESET} as a string ({@code com.acme.**=THREAD_SAFE},
     * {@code java.util.concurrent.*=UNDER_TEST}), as {@code Scenario.treat}: a package's first, then the class's.
     */
    String[] treat() default {};

    /**
     * Loops that are spins, as {@code Scenario.spinLoop}: {@code "pkg.Class#method[n]"}, {@code "pkg.Class#method:line"},
     * {@code "pkg.Class#method"}, {@code "pkg.Class#*"} or {@code "pkg.*"}. A run that ends in {@code STEP_LIMIT} names the loops its threads were going round.
     */
    String[] spinLoops() default {};

    /** Loops that are work, as {@code Scenario.workingLoop}. */
    String[] workingLoops() default {};

    /**
     * Loops where spin detection is aggressive, as {@code Scenario.aggressiveSpins} ({@code "pkg.Class#*"},
     * {@code "pkg.*"}).
     */
    String[] aggressiveSpins() default {};

    /** A limit on virtual time for each run ({@code "2s"}, {@code "500ms"}): {@code "none"} for none, even if a package sets one; empty for the nearest package's. */
    String timeLimit() default "";

    /** Faults the JVM may inject ({@code Scenario.faults}): each a choice that searches and seeds may take. */
    Fault[] faults() default {};

    /** The probability of each of {@link #faults} at each place it can happen, under a random schedule. Only with {@link #faults}. */
    double faultProbability() default 0.01;

    /**
     * The threads, by name, that {@link #faults} may happen on, as {@code Scenario.faults} names them: globs,
     * comma-separated, {@code *} for any characters and {@code !} to leave threads out ({@code "!main"}). Only with
     * {@link #faults}.
     */
    String faultThreads() default "*";

    /**
     * Customizers for any option the annotations don't have: each made with its no-argument constructor and applied, in
     * order, to the scenario the annotations describe, before a test's own {@link DeterminoTest#customizers}.
     */
    Class<? extends ScenarioCustomizer>[] customizers() default {};
}
