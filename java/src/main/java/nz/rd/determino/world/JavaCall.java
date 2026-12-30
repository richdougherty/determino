package nz.rd.determino.world;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Function;

/**
 * A call of Java that native code has made ({@link NativeCall#upcall}) and what the native code does after it. A
 * {@link NativeFunction} returns it, and goes on when the call is over; other threads can run meanwhile:
 *
 * <pre>{@code
 * library.method("Copier.copy", call ->
 *         call.upcall("Copier$Progress.copied", call.getObject(0), 1).thenApply(goOn -> (Boolean) goOn ? 1 : 0));
 * }</pre>
 *
 * Without {@link #thenApply}, the native method returns what the Java method returned. An exception that no step handles is thrown
 * by the native method, as the same object.
 */
public final class JavaCall {
    private record Step(Function<Object, Object> then, Function<JavaException, Object> handler) {}

    private final Deque<Step> steps = new ArrayDeque<>();

    JavaCall() {}

    /** Then this happens with the result. What it returns goes to the next step, or is the result of the native method. It may
     * return another JavaCall, to wait again. */
    public JavaCall thenApply(Function<Object, Object> next) {
        steps.add(new Step(next, null));
        return this;
    }

    /** If the call, or a step before this one, threw an exception, then this happens, and the native code has handled it. */
    public JavaCall exceptionally(Function<JavaException, Object> handler) {
        steps.add(new Step(null, handler));
        return this;
    }

    NativeCall.Outcome goOn(NativeCall.Outcome outcome) {
        while (!steps.isEmpty()) {
            Step step = steps.remove();
            NativeCall.Outcome before = outcome;
            if (before.exception() == null && step.then != null) {
                outcome = NativeCall.Outcome.of(() -> step.then.apply(before.value()));
            } else if (before.exception() != null && step.handler != null) {
                outcome = NativeCall.Outcome.of(() -> step.handler.apply(before.exception()));
            }
            if (outcome.value() instanceof JavaCall inner) {
                inner.steps.addAll(steps);
                steps.clear();
                return outcome;
            }
        }
        return outcome;
    }
}
