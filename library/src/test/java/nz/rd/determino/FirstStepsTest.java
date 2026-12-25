package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.interp.Ending;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.Test;

class FirstStepsTest {
    static class MakesARunItself {
        static final Run RUN = Determino.run(MakesARunItself::program);

        static int program() {
            return 1;
        }
    }

    /** Easily written in a test class, and it would end as an error from the library's inside. */
    @Test
    void aRunInsideARunIsRefusedInPlainWords() {
        Throwable t = assertThrows(ExceptionInInitializerError.class, () -> MakesARunItself.RUN.outcome());
        assertTrue(t.getCause() instanceof UnsupportedOperationException && t.getCause().getMessage().contains("the program makes a run itself"), "" + t.getCause());
        assertThrows(UnsupportedOperationException.class, () -> Determino.search(() -> Determino.run(() -> 1).outcome(), 10));
    }

    static int count;
    static int x, y, seenX, seenY;

    static String twoAdds() throws InterruptedException {
        Thread other = new Thread(() -> count++);
        other.start();
        count++;
        other.join();
        return "" + count;
    }

    static String storeThenLoad() throws InterruptedException {
        Thread other = new Thread(() -> {
            y = 1;
            seenX = x;
        });
        other.start();
        x = 1;
        seenY = y;
        other.join();
        return seenX + "," + seenY;
    }

    @Test
    void runsAMethodOfTheTestsOwnClassAndLeavesTheTestsStaticsAlone() {
        assertEquals("2", Determino.run(FirstStepsTest::twoAdds).outcome());
        assertEquals(0, count);
    }

    @Test
    void runsALambda() {
        assertEquals("hello", Determino.run(() -> "hel" + "lo".toLowerCase()).outcome());
    }

    @Test
    void anExceptionIsAnOutcome() {
        String outcome = Determino.run(() -> {
            throw new IllegalStateException("no");
        }).outcome();
        assertTrue(outcome.contains("IllegalStateException: no"), outcome);
    }

    @Test
    void aLambdaUsesSimpleValuesFromAroundIt() {
        String word = "x\\n\n".repeat(count + 1);
        int three = count + 3;
        long big = 1L << 40;
        char c = 'c';
        boolean yes = count == 0;
        Integer boxed = 1000 + count;
        String none = count == 0 ? null : "";
        Program all = () -> word + three + big + c + yes + boxed + none + 1.5f + (2.5 * three);
        Run run = Determino.run(all);
        assertEquals("x\\n\n31099511627776ctrue1000null1.57.5", run.outcome());
        assertEquals(run.outcome(), Determino.again(all, run.text()).outcome());
        assertEquals(run.outcome(), RunFile.read(run.line(), RunFile.code(run.line(), Code.of(all).classes())).outcome());
    }

    @Test
    void whatAProgramReturnsIsTextWhateverItsType() {
        assertEquals("5", Determino.run(() -> 5).outcome());
        assertEquals("true", Determino.run(() -> true).outcome());
        assertEquals("c", Determino.run(() -> 'c').outcome());
        assertEquals("2.5", Determino.run(() -> 2.5).outcome());
        assertEquals("null", Determino.run(() -> null).outcome());
    }

    @Test
    void refusesALambdaThatUsesTheTestItselfOrAnObject() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Determino.run(() -> toString())).getMessage().contains("the test itself"));
        Object o = new int[1];
        assertThrows(IllegalArgumentException.class, () -> Determino.run(() -> "" + o));
    }

    @Test
    void aSearchFindsTheLostUpdateAndSaysItTriedEverything() {
        Search s = Determino.search(FirstStepsTest::twoAdds, 20_000);
        assertEquals(Set.of("1", "2"), s.outcomes());
        assertTrue(s.finished());
        s.assertAlwaysWithinBound(o -> !o.equals("0"));
        s.assertSometimes("1");
    }

    @Test
    void aSearchThatStopsAtItsBoundDoesNotSayAlways() {
        Search s = Determino.search(FirstStepsTest::twoAdds, 3);
        assertFalse(s.finished());
        assertThrows(AssertionError.class, () -> s.assertAlways(o -> true));
        s.assertAlwaysWithinBound(o -> true);
    }

    @Test
    void bothLoadsMissTheStoresOnX86AndNotInTurns() {
        Search turns = Determino.search(FirstStepsTest::storeThenLoad, 20_000);
        assertTrue(turns.finished());
        turns.assertAlwaysWithinBound(o -> !o.equals("0,0"));
        Determino.on(Platform.hotspot(Platform.Arch.X86_64, Platform.Tier.C2)).search(FirstStepsTest::storeThenLoad, 20_000).assertSometimes("0,0");
    }

    @Test
    void whatHasNoModelFailsAndIsNoOutcome() {
        assertThrows(UnsupportedOperationException.class, () -> Determino.run(() -> "" + ProcessHandle.current().info().command().isPresent()));
    }

    static String saysItIsStuck() {
        return "stuck: not really";
    }

    static String throwsOne() {
        throw new IllegalStateException("no");
    }

    static String saysTheRuleIsBroken() {
        return "the rule is broken";
    }

    /** How a run ended isn't read off its words. */
    @Test
    void howARunEnded() {
        assertEquals(Ending.RETURNED, Determino.run(FirstStepsTest::saysItIsStuck).ending());
        Search s = Determino.search(FirstStepsTest::saysItIsStuck, 10);
        s.assertNever(Ending.STUCK);
        assertEquals(Set.of("stuck: not really"), s.outcomes(Ending.RETURNED));
        assertEquals(Ending.THREW, Determino.run(FirstStepsTest::throwsOne).ending());
        AssertionError e = assertThrows(AssertionError.class, () -> Determino.search(FirstStepsTest::throwsOne, 10).assertNever(Ending.THREW));
        assertTrue(e.getMessage().startsWith("a run ends THREW: throws "), e.getMessage());
        Determino.search(FirstStepsTest::saysTheRuleIsBroken, 10).everywhere(world -> true);
    }

    static String throwsAndLeavesOneWaiting() {
        Object never = new Object();
        new Thread(() -> {
            synchronized (never) {
                try {
                    never.wait();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        }, "Ann").start();
        throw new IllegalStateException("no");
    }

    @Test
    void oneThrewAndAnotherIsStuck() {
        Run run = Determino.run(FirstStepsTest::throwsAndLeavesOneWaiting);
        assertEquals(Ending.THREW_AND_STUCK, run.ending());
        assertTrue(run.outcome().startsWith("throws ") && run.outcome().contains("; stuck: "), run.outcome());
        Search s = Determino.search(FirstStepsTest::throwsAndLeavesOneWaiting, 100);
        assertThrows(AssertionError.class, () -> s.assertNever(Ending.STUCK));
        assertThrows(AssertionError.class, () -> s.assertNever(Ending.THREW));
        s.assertNever(Ending.CUT);
    }

    static boolean yes() {
        return true;
    }

    static char letter() {
        return 'x';
    }

    static Object nothing() {
        return null;
    }

    static java.util.List<Object> list() {
        return java.util.List.of(1, "x");
    }

    /** A lambda's method has a name that no Java code can write. */
    @Test
    void aFailureOfALambdaSaysHowToRunItAgain() {
        String e = assertThrows(AssertionError.class, () -> Determino.search(() -> 5).assertAlways("6"::equals)).getMessage();
        assertTrue(e.contains("This run again: Determino.again(() -> ... the same lambda ..., \"run1:"), e);
    }

    record Point(int x, int y) {}

    static Object point() {
        return new Point(1, 2);
    }

    static double half() {
        return 0.5;
    }

    /** An outcome reads as {@link String#valueOf} would have it, a boolean and a char too, which a JVM keeps as ints. */
    @Test
    void whatAMethodReturnsAsText() {
        assertEquals("true", Determino.run(FirstStepsTest::yes).outcome());
        assertEquals("x", Determino.run(FirstStepsTest::letter).outcome());
        assertEquals("null", Determino.run(FirstStepsTest::nothing).outcome());
        assertEquals("0.5", Determino.run(FirstStepsTest::half).outcome());
        assertEquals("[1, x]", Determino.run(FirstStepsTest::list).outcome());
        assertEquals("Point[x=1, y=2]", Determino.run(FirstStepsTest::point).outcome());
    }
}
