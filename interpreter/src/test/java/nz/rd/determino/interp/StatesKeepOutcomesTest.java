package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * A small program in which two states differ in one thing only, a thing that the digest once left out: the search by
 * states seen took the second for the first and lost its outcome. (vm.MachineStateTest looks at the digests themselves.)
 */
class StatesKeepOutcomesTest {
    /** Which call site a linked class was made for (vm.Indy): the first linked has one name whichever it is. */
    @Test
    void whichLambdaWasLinked() {
        Referee referee = new Referee(Platform.sequential(), PlainTest.SOURCE);
        referee.states = true; // by sleep sets the search would not end: the other thread's loop has no last schedule
        Referee.Search s = referee.search(Lambda.class.getName() + "#go", 5_000);
        assertTrue(s.exhaustive(), "the search reached its bound");
        assertEquals(Set.of("a", "b"), s.outcomes().keySet());
    }

    /**
     * The first thread links one of two lambdas by a race on {@code y}, and stops at the same place before {@code z}
     * either way. The other waits for {@code z} in a loop, so that it can always go on too: the search looks at a state
     * only where more than one step could come next.
     */
    public static class Lambda extends Thread {
        static int y;
        static volatile int z;
        static Object out;

        static Object go() throws Exception {
            Thread first = new Lambda();
            Thread other = new Other();
            first.start();
            other.start();
            first.join();
            other.join();
            return out;
        }

        @Override
        public void run() {
            Supplier<String> s = y == 0 ? () -> "a" : () -> "b";
            z = 1;
            out = s.get();
        }
    }

    static class Other extends Thread {
        @Override
        public void run() {
            Lambda.y = 1;
            while (Lambda.z == 0) { }
        }
    }
}
