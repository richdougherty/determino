package nz.rd.determino.world;

import java.util.Optional;

/**
 * A thread of a JVM and what it waits for.
 *
 * @param state RUNNABLE, BLOCKED, WAITING or TIMED_WAITING
 * @param on the monitor or lock that it waits for, such as {@code java.lang.Object@4711}
 * @param owner the thread that has that monitor or lock
 */
public record Waits(EmulatedThread thread, Thread.State state, Optional<String> on, Optional<EmulatedThread> owner) {}
