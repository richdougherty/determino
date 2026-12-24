package nz.rd.determino.internal.sandbox;

import java.lang.invoke.MethodHandle;

/**
 * A method handle to call with its arguments in an array, over and over. {@link MethodHandle#invokeWithArguments} adapts
 * the handle anew each time, which made most of what a step on an atomic allocated: here it is adapted once.
 */
final class ArrayCall {
    final MethodHandle handle;
    private final int arguments;
    private final MethodHandle spread;

    ArrayCall(MethodHandle handle) {
        this.handle = handle;
        this.arguments = handle.type().parameterCount();
        this.spread = handle.asType(handle.type().generic()).asSpreader(Object[].class, arguments);
    }

    /** As {@code handle.invokeWithArguments(args)}. */
    Object call(Object[] args) throws Throwable {
        if (args.length != arguments) {
            return handle.invokeWithArguments(args); // Which says what is wrong.
        }
        return (Object) spread.invokeExact(args);
    }
}
