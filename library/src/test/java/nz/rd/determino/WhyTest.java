package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import nz.rd.determino.interp.Ending;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.Test;

/** A failure told in a sentence; and no sentence where it wouldn't be sure. */
class WhyTest {
    static class Till {
        int balance = 100;
    }

    static int bothPay() throws InterruptedException {
        Till till = new Till();
        Thread ann = new Thread(() -> till.balance -= 20, "Ann");
        ann.start();
        till.balance -= 30;
        ann.join();
        return till.balance;
    }

    @Test
    void aValueThatWasWrittenOver() {
        String e = assertThrows(AssertionError.class, () -> Determino.search(WhyTest::bothPay, 1000).assertAlways(o -> !o.equals("70"))).getMessage();
        String line = " \\(WhyTest\\.java:\\d+\\)";
        assertTrue(e.lines().anyMatch(l -> l.matches("A value was lost\\. Ann wrote 80 to WhyTest\\$Till\\.balance" + line + ", and main wrote 70 over it" + line + " before anybody had read it\\.")), e);
        assertTrue(e.lines().anyMatch(l -> l.matches("main had last looked there when it held 100" + line + "\\.")), e);
        assertTrue(e.contains("\nIn the nearest run that goes right, main writes there before Ann writes there.\n"), e);
    }

    static class Queue {
        static Object[] items;
    }

    static String clearsTooLate() throws InterruptedException {
        Queue.items = new Object[] {1, 7};
        Thread producer = new Thread(() -> Queue.items[1] = 23, "producer");
        producer.start();
        Queue.items[1] = null;
        producer.join();
        return "" + Queue.items[1];
    }

    /** An array has no name; the field that holds it does. */
    @Test
    void aSlotIsToldByTheFieldThatHoldsTheArray() {
        String why = why(WhyTest::clearsTooLate, "null");
        assertTrue(why.startsWith("A value was lost. producer wrote 23 to WhyTest$Queue.items[1] ("), why);
        assertFalse(why.contains("had last looked"), why);
    }

    private static String why(Program p, String outcome) {
        Search s = Determino.search(p, 3000);
        Beside nearest = s.run(outcome).nearest(r -> !r.outcome().equals(outcome));
        assertNotNull(nearest, s.toString());
        return Why.of(nearest.run(), nearest);
    }

    static int left;

    static void pays(int amount) {
        if (left >= amount) {
            left -= amount;
        }
    }

    /** Nothing is lost here: Bob reads what Ann wrote and takes from it. What was wrong is what had been decided before. */
    static int decidesTooEarly() throws InterruptedException {
        left = 100;
        Thread ann = new Thread(() -> pays(80), "Ann"), bob = new Thread(() -> pays(70), "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        return left;
    }

    static String nothingLost() throws InterruptedException {
        AtomicInteger n = new AtomicInteger(1);
        Thread ann = new Thread(() -> n.updateAndGet(x -> x * 2), "Ann");
        ann.start();
        n.updateAndGet(x -> x + 3);
        ann.join();
        return "" + n;
    }

    /** Ann's name is written over unread in every run, and has nothing to do with the outcome. */
    static class Seen {
        static String last;
        static boolean open;
        static int in;
    }

    static int somethingElse() throws InterruptedException {
        Seen.open = true;
        Seen.in = 0;
        Thread ann = new Thread(() -> {
            Seen.last = "Ann";
            if (Seen.open) {
                Seen.in = 1;
            }
        }, "Ann");
        ann.start();
        Seen.last = "main";
        Seen.open = false;
        ann.join();
        return Seen.in;
    }

    @Test
    void aDecisionOnAnOldValue() {
        String line = " \\(WhyTest\\.java:\\d+\\)", why = why(WhyTest::decidesTooEarly, "-50"), first = why.lines().toList().get(0);
        String told = "A value changed between a look and what was done after it\\. %s read 100 from WhyTest\\.left" + line + "; then %s wrote %s there" + line + "; and %s read %s" + line + " and wrote -50 there" + line + "\\.";
        assertTrue(first.matches(told.formatted("Bob", "Ann", 20, "Bob", 20)) || first.matches(told.formatted("Ann", "Bob", 30, "Ann", 30)), why);
    }

    static class Account {
        int money;
    }

    static void move(Account from, Account to) {
        synchronized (from) {
            synchronized (to) {
                from.money--;
                to.money++;
            }
        }
    }

    static String twoAccounts() throws InterruptedException {
        Account a = new Account(), b = new Account();
        Thread ann = new Thread(() -> move(a, b), "Ann");
        ann.start();
        move(b, a);
        ann.join();
        return "done";
    }

    static String aLockAndAJoin() throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        Thread ann = new Thread(() -> {
            lock.lock();
            lock.unlock();
        }, "Ann");
        ann.start();
        lock.lock();
        ann.join();
        lock.unlock();
        return "done";
    }

    static class Broken {
        static final int VALUE = parse("x");

        static int parse(String s) {
            return Integer.parseInt(s);
        }
    }

    static int usesABrokenClass() throws InterruptedException {
        Thread ann = new Thread(() -> System.out.println(Broken.VALUE), "Ann");
        ann.start();
        ann.join();
        return 7;
    }

    /** The outcome is the exception, though main returns 7; the text says who threw it, where, and why. */
    @Test
    void anExceptionHasItsPlaceAndItsCause() {
        String at = " at WhyTest\\.", line = "\\(WhyTest\\.java:\\d+\\)\n";
        String e = assertThrows(AssertionError.class, () -> Determino.search(WhyTest::usesABrokenClass).assertAlways("7"::equals)).getMessage();
        assertTrue(e.matches("(?s).*Ann threw java\\.lang\\.ExceptionInInitializerError\n(  at \\S+\n)?" + " " + at + "lambda\\$\\w+\\$\\d+" + line
                + "caused by java\\.lang\\.NumberFormatException: For input string: \"x\"\n  at NumberFormatException\\.forInputString\\(\\S+\n"
                + " " + at.replace("WhyTest", "WhyTest\\$Broken") + "parse" + line + ".*"), e);
    }

    static int startsAProcess() throws java.io.IOException {
        return new ProcessBuilder("ls").start().hashCode();
    }

    @Test
    void whatIsNotModelledHasTheLineThatAskedForIt() {
        for (org.junit.jupiter.api.function.Executable x : List.<org.junit.jupiter.api.function.Executable>of(() -> Determino.search(WhyTest::startsAProcess), () -> Determino.run(WhyTest::startsAProcess))) {
            String e = assertThrows(UnsupportedOperationException.class, x).getMessage();
            assertTrue(e.startsWith("not modelled: ") && e.matches(".*, asked for in WhyTest\\.startsAProcess\\(WhyTest\\.java:\\d+\\)"), e);
        }
    }

    static String nobodyOpens() throws InterruptedException {
        CountDownLatch one = new CountDownLatch(1);
        one.await();
        return "done";
    }

    private static String stuck(Program p) {
        return assertThrows(AssertionError.class, () -> Determino.search(p, 1000).assertNeverWithinBound(Ending.STUCK)).getMessage();
    }

    @Test
    void aDeadlockIsWhoWaitsForWhom() {
        String at = "WhyTest\\.java:\\d+", e = stuck(WhyTest::twoAccounts);
        List<String> lines = e.lines().dropWhile(l -> !l.startsWith("A deadlock")).limit(3).toList();
        assertEquals("A deadlock: two threads wait for each other.", lines.get(0), e);
        assertTrue(e.lines().anyMatch("T0 is main, T1 is Ann."::equals), e);
        assertTrue(lines.get(1).matches("  main waits at " + at + " for the lock of WhyTest\\$Account@\\w+, which Ann took at " + at), e);
        assertTrue(lines.get(2).matches("  Ann waits at " + at + " for the lock of WhyTest\\$Account@\\w+, which main took at " + at), e);

        assertTrue(e.contains(" main takes the lock of WhyTest$Account@") && e.lines().anyMatch(l -> l.matches(".* (main|Ann) comes to the lock of WhyTest\\$Account@\\w+, which (main|Ann) has .*")), e);

        e = stuck(WhyTest::aLockAndAJoin);
        lines = e.lines().dropWhile(l -> !l.startsWith("A deadlock")).limit(3).toList();
        assertTrue(lines.get(1).matches("  main waits at " + at + " for the end of Ann"), e);
        assertTrue(lines.get(2).matches("  Ann waits at " + at + " for ReentrantLock@\\w+, which main has"), e);

        assertFalse(stuck(WhyTest::nobodyOpens).contains("A deadlock"));
    }

    @Test
    void whereNothingWasLostNothingIsSaid() {
        assertEquals(null, why(WhyTest::nothingLost, "5"));
        assertEquals(null, why(WhyTest::nothingLost, "8"));
        assertEquals(null, why(WhyTest::somethingElse, "0"));
        assertEquals(null, why(WhyTest::somethingElse, "1"));
    }

    static String notifiesOnce(boolean asksFirst) throws InterruptedException {
        Object bell = new Object();
        boolean[] rung = new boolean[1];
        Thread ann = new Thread(() -> {
            synchronized (bell) {
                rung[0] = true;
                bell.notify();
            }
        }, "Ann");
        ann.start();
        synchronized (bell) {
            if (!asksFirst || !rung[0]) {
                bell.wait();
            }
        }
        ann.join();
        return "heard";
    }

    static String waitsWithoutAsking() throws InterruptedException {
        return notifiesOnce(false);
    }

    static String asksFirst() throws InterruptedException {
        return notifiesOnce(true);
    }

    static String nobodyRings() throws InterruptedException {
        Object bell = new Object();
        synchronized (bell) {
            bell.wait();
        }
        return "heard";
    }

    @Test
    void aSignalThatCameTooEarly() {
        String line = " \\(WhyTest\\.java:\\d+\\)";
        for (Platform p : new Platform[] {Platform.sequential(), Platform.hotspot(Platform.Arch.X86_64, Platform.Tier.C2)}) {
            Search s = Determino.on(p).search(WhyTest::waitsWithoutAsking, 3000);
            String e = assertThrows(AssertionError.class, () -> s.assertNeverWithinBound(Ending.STUCK)).getMessage();
            assertTrue(e.lines().anyMatch(l -> l.matches("A signal was missed\\. Ann notified on Object@\\w+" + line + " when nobody waited there; main waits for it now" + line + ", and nobody is left who would notify again\\.")), e);
            assertTrue(e.contains(" Ann takes the lock of Object@") && e.contains(" Ann gives back the lock of Object@"), e);
        }
        assertEquals(java.util.Set.of("heard"), Determino.on(Platform.sequential()).search(WhyTest::asksFirst, 3000).outcomes());
        assertFalse(stuck(WhyTest::nobodyRings).contains("A signal"));
    }
}
