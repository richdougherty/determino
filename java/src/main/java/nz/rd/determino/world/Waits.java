package nz.rd.determino.world;

import java.util.Optional;

/**
 * A thread of a JVM and what it waits for.
 *
 * @param state RUNNABLE, BLOCKED, WAITING or TIMED_WAITING
 * @param on the monitor or lock that it waits for, such as {@code java.lang.Object@4711}, or
 *     {@code initialization of A} if another thread is initializing the class A, which it needs; the state is then RUNNABLE
 * @param owner the thread that has that monitor or lock, or that initializes the class
 */
public record Waits(EmulatedThread thread, Thread.State state, Optional<String> on, Optional<EmulatedThread> owner) {}
