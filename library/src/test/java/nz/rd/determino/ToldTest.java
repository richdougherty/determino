package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.MethodNode;

/** What a person reads of a run, where the test calls other people's code: that of a queue's failure didn't say what was written, nor for which line of the test. */
class ToldTest {
    static AtomicIntegerArray slots;
    static MethodNode node;
    static volatile int n;

    static int takenAndCleared() throws InterruptedException {
        slots = new AtomicIntegerArray(2);
        Thread ann = new Thread(() -> slots.lazySet(1, 7), "Ann");
        ann.start();
        slots.lazySet(1, 0);
        ann.join();
        return slots.get(1);
    }

    /** A call into the JDK that does one thing is told as that thing, with its value. */
    @Test
    void aCallIntoTheJdkSaysWhatItDid() {
        String told = Determino.run(ToldTest::takenAndCleared, "Ann to end").told();
        assertTrue(told.matches("(?s).*Ann writes int\\[\\]@\\w+\\[1\\] = 7 \\(AtomicIntegerArray\\.lazySet\\)   ToldTest\\.lambda.*main writes int\\[\\]@\\w+\\[1\\] = 0 \\(AtomicIntegerArray\\.lazySet\\)   ToldTest\\.takenAndCleared.*"), told);
    }

    static int bothSet() throws InterruptedException {
        node = new MethodNode();
        Thread ann = new Thread(() -> node.visitMaxs(1, 1), "Ann");
        ann.start();
        node.visitMaxs(2, 2);
        ann.join();
        return node.maxStack * 10 + node.maxLocals;
    }

    /** Code from another jar: first the test's own line that called it, then its steps; and beside the nearest good run, the same. */
    @Test
    void theTestsOwnLineComesBeforeTheLibrarysSteps() {
        Search s = Determino.search(ToldTest::bothSet, 1000);
        List<String> told = s.run("12").told().lines().toList();
        int call = told.indexOf(told.stream().filter(l -> l.startsWith("      Ann calls MethodNode.visitMaxs   ToldTest.")).findFirst().orElseThrow());
        assertTrue(told.get(call + 1).contains("Ann writes MethodNode@") && told.get(call + 1).contains(".maxStack = 1   MethodNode.visitMaxs("), told.get(call + 1));
        String e = assertThrows(AssertionError.class, () -> s.assertAlways(o -> !o.equals("12"))).getMessage();
        assertTrue(e.contains("\n      called at ToldTest."), e);
    }

    static int alone() throws InterruptedException {
        n = 0;
        Thread ann = new Thread(() -> n = 1, "Ann");
        ann.start();
        for (int i = 0; i < 30; i++) {
            n++;
        }
        ann.join();
        return n;
    }

    /** In a failure's text a long stretch of one thread alone is told by its two ends; told() has all of it. */
    /** What the machine does before the program's first line is no call of the program's. */
    @Test
    void aRunBeginsWithMain() {
        String told = Determino.run(ToldTest::bothSet).told();
        assertTrue(told.stripLeading().startsWith("0  main begins"), told);
    }

    @Test
    void aLongStretchOfOneThreadIsShort() {
        Run run = Determino.run(ToldTest::alone);
        assertTrue(run.told().lines().count() > 60);
        String brief = run.told(0, true);
        assertTrue(brief.lines().count() < 30 && brief.contains("... main goes on alone, "), brief);
        assertEquals(run.told().lines().reduce((a, b) -> b), brief.lines().reduce((a, b) -> b));
        assertFalse(run.told().contains("goes on alone"));
    }

    static String swaps() throws InterruptedException {
        AtomicInteger number = new AtomicInteger(1);
        AtomicReference<String> word = new AtomicReference<>("a");
        Thread ann = new Thread(() -> {
            number.compareAndSet(1, 2);
            word.compareAndSet("a", "b");
        }, "Ann");
        ann.start();
        number.compareAndSet(1, 5);
        word.compareAndExchange("a", "c");
        ann.join();
        return number + word.get();
    }

    /** A compare-and-set that finds another value has only read. */
    @Test
    void aSwapThatFailsWritesNothing() {
        Search s = Determino.on(Platform.sequential()).search(ToldTest::swaps, 2000);
        assertEquals(Set.of("2b", "2c", "5b", "5c"), s.outcomes());
        String annFirst = s.run("2b").told();
        assertTrue(annFirst.contains(" Ann writes AtomicInteger@") && annFirst.contains(".value = 2 (AtomicInteger.compareAndSet)"), annFirst);
        assertTrue(annFirst.contains(".value = 2, and writes nothing: it expected 1 (AtomicInteger.compareAndSet)"), annFirst);
        assertTrue(annFirst.contains(".value = \"b\", and writes nothing: it expected \"a\" (AtomicReference.compareAndExchange)"), annFirst);
        assertFalse(annFirst.contains("main writes AtomicInteger@"), annFirst);
    }

    static int longAlone() throws InterruptedException {
        n = 0;
        Thread ann = new Thread(() -> n = 1, "Ann");
        ann.start();
        for (int i = 0; i < 200; i++) {
            n++;
        }
        ann.join();
        return n;
    }

    /** Where no run beside it goes right the failure says so, and how many were tried. */
    @Test
    void noRunBesideItGoesRight() {
        String all = assertThrows(AssertionError.class, () -> Determino.search(ToldTest::swaps, 2000).assertAlways(o -> false)).getMessage();
        assertTrue(all.lines().anyMatch(l -> l.matches("No run beside this one was found to go right: all \\d+ were tried that part from it at one step\\.")), all);
        String some = assertThrows(AssertionError.class, () -> Determino.on(Platform.sequential()).search(ToldTest::longAlone, 5).assertAlwaysWithinBound(o -> false)).getMessage();
        assertTrue(some.contains("No run beside this one was found to go right: of those that part from it at one step, the latest 300 were tried."), some);
    }
}
