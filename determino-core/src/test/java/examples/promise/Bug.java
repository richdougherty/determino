package examples.promise;

/** Bugs that can be planted in the toy, one at a time, to check that determino finds them. */
public enum Bug {
    NONE,
    /** onComplete adds its callback with a plain set() after reading the state, instead of a CAS. */
    LOST_CALLBACK,
    /** tryComplete dispatches the callbacks it saw before its CAS has succeeded. */
    DOUBLE_DISPATCH,
    /** isCompleted/value use a fast-path cache in plain (non-volatile) fields. */
    UNSAFE_CACHE,
    /** Pool workers wait with "if (queue.isEmpty())" instead of "while". */
    POOL_IF,
    /** linkRootOf links the inner promise to the root but forgets to move its existing callbacks. */
    LINK_DROPS_CALLBACKS,
    /** tryComplete0 trusts that the promise Link.promise returned is the root, and CASes its state to the result. */
    TRUST_ROOT;

    /** Set once by a scenario before it starts any threads. */
    static Bug active = NONE;

    static boolean is(Bug bug) {
        return active == bug;
    }
}
