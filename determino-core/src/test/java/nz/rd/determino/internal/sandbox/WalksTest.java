package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.InvocationTargetException;
import org.junit.jupiter.api.Test;

class WalksTest {
    @Test
    void theFirstFrameIsTheCallers() {
        assertEquals(
                "theFirstFrameIsTheCallers",
                Walks.<String>walk(frames -> frames.findFirst().orElseThrow().getMethodName()));
    }

    /** What JDK 25's StackWalker throws where the stack gives as it makes its frames. */
    @Test
    void anOverflowInTheWalkerComesOutAsItself() {
        StackOverflowError overflow = new StackOverflowError();
        InternalError wrapped = new InternalError(new InvocationTargetException(overflow));
        assertSame(overflow, assertThrows(StackOverflowError.class, () -> Walks.walk(frames -> {
            throw wrapped;
        })));
    }

    @Test
    void anyOtherInternalErrorStays() {
        InternalError other = new InternalError(new IllegalStateException());
        assertSame(other, assertThrows(InternalError.class, () -> Walks.walk(frames -> {
            throw other;
        })));
    }
}
