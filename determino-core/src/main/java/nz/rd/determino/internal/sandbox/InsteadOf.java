package nz.rd.determino.internal.sandbox;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * On a hook that takes the place of a call of the JDK's: which one. {@link JdkHooks} makes one table of them, which the
 * rewriter looks calls up in. The descriptor is the hook's own: that of the JDK's method, with the receiver first for an
 * instance method, and the call's site last if the hook takes it ({@link #site}).
 *
 * <p>A hook that names a method no JDK has would let the real one run, so {@code JdkHooksTest} looks each up in the JDK that
 * runs the tests.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@interface InsteadOf {
    /**
     * The JDK's methods: {@code java.lang.System.nanoTime} for a static one, {@code java.net.URL#openStream} for an
     * instance method, as the call names its class. Several for a method called through more than one class.
     */
    String[] value();

    /** Whose calls. */
    Code in() default Code.PROGRAM;

    /**
     * Whether a call that names a subclass is meant too: of the program's or a library's, whose own method, if it has one,
     * the hook must call. {@code java.lang.Object} is every class's.
     */
    boolean subclasses() default false;

    /**
     * Whether it is {@code super.m()} in a subclass that the hook stands for, not a call through a reference. The hook takes
     * the class that the call names after the call's own arguments, to look from there up.
     */
    boolean ofSuper() default false;

    /** Whether the hook takes the call's site ({@link Sites}), an int, after the call's own arguments. */
    boolean site() default false;

    /** Whose code a call is in. */
    enum Code {
        /** The program's, a library's or the logging copies': the JDK's other copies call the JDK's method. */
        PROGRAM,
        /** All that is rewritten but the copies of the JDK's classes. */
        NOT_COPIES,
        /** All that is rewritten. */
        ALL
    }
}
