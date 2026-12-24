package nz.rd.determino.junit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import nz.rd.determino.Fault;
import nz.rd.determino.MemoryModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * A JUnit test whose body runs inside determino's sandbox, as a {@link nz.rd.determino.Scenario}: its
 * threads, monitors, memory, clock, disk and network are the run's, and determino chooses the order in which its
 * threads run. It passes if every run it makes finishes cleanly: the method returns, and no thread dies of an
 * exception that nothing caught. Otherwise it fails, saying what happened, with the schedule that replays it (paste
 * it into {@link #replay}).
 *
 * <p>The runs: the usual schedule (each thread runs until it blocks or ends, then the next), or with {@link #explore}
 * every schedule within that many departures of it (a departure is a choice that differs from the usual one: another
 * thread runs, a read sees an older write); then {@link #seeds} random ones (PCT ones with {@link #pct}), a second's worth
 * where nothing is said. It stops at the first phase that fails. The system properties {@code determino.seeds}, {@code determino.seed} and
 * {@code determino.replay} override these for a whole build (see {@link Determino}), which checks a scenario built in
 * code the same way.
 *
 * <p>The sandbox is the class's {@link DeterminoSettings}, with this annotation's own settings over it. For an option
 * the annotations don't have, name a {@link ScenarioCustomizer} with {@link #customizers}.
 *
 * <p>The method runs on a new instance of its class made inside the run, with the class's no-argument constructor,
 * so the class can't be abstract or an inner ({@code @Nested}) class. JUnit's lifecycle methods ({@code @BeforeEach}
 * and the rest) would run outside, on another instance, so a class with any (its own or inherited) fails: do the
 * setup in the test's body. Parameters aren't supported. The class must not be in determino's own packages
 * ({@code nz.rd.determino.*}), which the sandbox runs as it is. A test inherited from a superclass runs on the
 * subclass, with the subclass's {@link DeterminoSettings}.
 *
 * <pre>
 * &#64;DeterminoTest(explore = 2)
 * void counterIsSafe() throws Exception { ... }
 * </pre>
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Test
@ExtendWith(DeterminoExtension.class)
public @interface DeterminoTest {
    /**
     * Random schedules to try, seeds {@link #seed} on, after the usual run or the search. By default (-1), after the
     * usual run, as many as make 100,000 steps with it: about a second's worth, and the same ones on every machine; and none
     * after a search. 0: none.
     */
    int seeds() default Determino.UNSAID;

    /** The first seed of {@link #seeds}. */
    long seed() default 0;

    /**
     * {@link #seeds} under PCT ({@code Oracle.pct}) of this depth instead of uniformly random departures: the number
     * of priority changes a run makes, plus one. A bug that needs {@code d} ordering constraints needs depth
     * {@code d}. 0 for plain random schedules.
     */
    int pct() default 0;

    /** Every schedule within this many departures from the usual one (a bounded search); -1 for none. */
    int explore() default -1;

    /** At most this many runs of {@link #explore}; a search cut short passes on what it saw. 0 for no limit. */
    int maxRuns() default 0;

    /** At most this long for {@link #explore}, by the host's clock ({@code "30s"}); a search cut short passes on what it saw. Empty for no limit. */
    String maxTime() default "";

    /** Makes {@link #explore}'s runs on this many threads at once, with the same result: 0 for as many as there are processors. */
    int threads() default 1;

    /** A schedule to replay, as a failure printed it: only that run. */
    String replay() default "";

    /**
     * The memory model, as {@code Scenario.memoryModel}: at most one, in place of the class's
     * ({@link DeterminoSettings#memoryModel}). None (the default) for the class's, else its package's, else the
     * build's, else the edition's own.
     */
    MemoryModel[] memoryModel() default {};

    /**
     * The edition, by name, as {@link DeterminoSettings#edition}, in place of the class's. Empty (the default)
     * for the class's, else its package's, else the build's ({@code -Ddetermino.edition=NAME}).
     */
    String edition() default "";

    /**
     * Options by name, as {@link DeterminoSettings#with}, after the class's {@code with} and {@code without}: a test's
     * own win ({@code with = "strictStalls"}).
     */
    String[] with() default {};

    /** On/off options by name turned off, as {@link DeterminoSettings#without}, after this test's {@link #with}. */
    String[] without() default {};

    /**
     * Classes treated as a preset, each {@code scope=PRESET} as a string ({@code com.acme.**=THREAD_SAFE},
     * {@code java.util.concurrent.*=UNDER_TEST}), as {@code Scenario.treat}, after the class's: of two rules for
     * one scope, this test's wins.
     */
    String[] treat() default {};

    /** Loops that are spins, as {@code Scenario.spinLoop}, as well as the class's. */
    String[] spinLoops() default {};

    /** Loops that are work, as {@code Scenario.workingLoop}, as well as the class's. */
    String[] workingLoops() default {};

    /** Loops where spin detection is aggressive, as {@code Scenario.aggressiveSpins}, as well as the class's. */
    String[] aggressiveSpins() default {};

    /** A limit on virtual time for each run ({@code "2s"}, {@code "500ms"}): {@code "none"} for none, even if the class sets one; empty for the class's. */
    String timeLimit() default "";

    /**
     * Faults the JVM may inject, as {@link DeterminoSettings#faults}. If any are given, they, {@link #faultProbability}
     * and {@link #faultThreads} replace the class's three. A {@link #faultProbability} or {@link #faultThreads} without
     * them is an error.
     */
    Fault[] faults() default {};

    /** As {@link DeterminoSettings#faultProbability}, with {@link #faults}. */
    double faultProbability() default 0.01;

    /** As {@link DeterminoSettings#faultThreads}, with {@link #faults}. */
    String faultThreads() default "*";

    /** Customizers applied, in order, after this test's other settings and the class's customizers. */
    Class<? extends ScenarioCustomizer>[] customizers() default {};
}
