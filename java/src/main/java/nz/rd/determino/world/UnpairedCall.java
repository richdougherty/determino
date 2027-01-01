package nz.rd.determino.world;

import java.util.Optional;

/**
 * A call of one of two methods that belong together, without the other: an entry of {@link World#unpairedCalls}.
 *
 * @param object what was acquired, such as {@code shop.Connection@4711}
 * @param call which thread called the method, and where
 * @param isRelease whether it is a call of the releasing method, with nothing to release; otherwise it is one of the acquiring method, not
 *     released so far
 * @param earlier the call that had released the object before, if there is one
 */
public record UnpairedCall(String object, Race.Access call, boolean isRelease, Optional<Race.Access> earlier) {
    @Override
    public String toString() {
        String at = call.threadName() + " at " + call.location() + ", step " + call.step();
        if (!isRelease) {
            return object + " is not released: acquired by " + at;
        }
        return object + " is released by " + at + earlier.map(e -> ": already released by " + e.threadName() + " at " + e.location()
                + ", step " + e.step()).orElse(": not acquired before");
    }
}
