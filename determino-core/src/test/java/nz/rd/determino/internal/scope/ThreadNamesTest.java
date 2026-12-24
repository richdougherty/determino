package nz.rd.determino.internal.scope;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/** {@link ThreadNames}: globs on thread names, with ! to leave threads out. */
class ThreadNamesTest {
    @Test
    void globsNameThreadsAndBangLeavesThemOut() {
        Predicate<String> all = ThreadNames.parse("*");
        assertTrue(all.test("main") && all.test("") && all.test("worker-1"));
        Predicate<String> workers = ThreadNames.parse("worker-*");
        assertTrue(workers.test("worker-1") && workers.test("worker-"));
        assertFalse(workers.test("main") || workers.test("a-worker-1"));
        Predicate<String> notMain = ThreadNames.parse("!main");
        assertTrue(notMain.test("worker-1") && notMain.test("main-2"));
        assertFalse(notMain.test("main"));
        Predicate<String> pools = ThreadNames.parse("pool-*, !pool-1-*");
        assertTrue(pools.test("pool-2-thread-1"));
        assertFalse(pools.test("pool-1-thread-1") || pools.test("main"));
        Predicate<String> oneDigit = ThreadNames.parse("worker-?");
        assertTrue(oneDigit.test("worker-1"));
        assertFalse(oneDigit.test("worker-12") || oneDigit.test("worker-"));
        assertTrue(ThreadNames.parse("a.b(c)").test("a.b(c)"), "only * and ? are special");
        assertFalse(ThreadNames.parse("a.b").test("axb"));
        assertThrows(IllegalArgumentException.class, () -> ThreadNames.parse(""));
        assertThrows(IllegalArgumentException.class, () -> ThreadNames.parse("a,,b"));
    }
}
