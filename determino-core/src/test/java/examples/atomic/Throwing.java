package examples.atomic;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** What an atomic's functional update does with a function that throws, and with a null. */
public final class Throwing {
    private Throwing() {}

    /** A function that throws, and null to accumulate: the program sees its own exception, and its function the null. */
    public static String throwsAndNull() {
        String thrown;
        try {
            thrown = "" + new AtomicInteger().updateAndGet(v -> { throw new IllegalStateException("mine"); });
        } catch (IllegalStateException e) {
            thrown = e.getMessage();
        }
        return thrown + " " + new AtomicReference<>("a").accumulateAndGet(null, (v, x) -> v + x);
    }
}
