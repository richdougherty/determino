package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.Test;

class ScriptTest {
    static int balance = 100;
    static final Object lock = new Object();

    static void pay(int amount) {
        int before = balance;
        balance = before - amount;
    }

    static String twoPay() throws InterruptedException {
        Thread ann = new Thread(() -> pay(10), "Ann");
        Thread bob = new Thread(() -> pay(20), "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        return "" + balance;
    }

    static String twoPayUnderALock() throws InterruptedException {
        Thread ann = new Thread(() -> {
            synchronized (lock) {
                pay(10);
            }
        }, "Ann");
        Thread bob = new Thread(() -> {
            synchronized (lock) {
                pay(20);
            }
        }, "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        return "" + balance;
    }

    static final String WRITE = "the write of ScriptTest.balance";

    @Test
    void whoGoesHowFar() {
        assertEquals("70", Determino.run(ScriptTest::twoPay).outcome());
        Run lost = Determino.run(ScriptTest::twoPay, "Ann to " + WRITE, "Bob to end", "Ann to end");
        assertEquals("90", lost.outcome());
        assertEquals("90", Determino.again(ScriptTest::twoPay, lost.line()).outcome());
        // The same place by its line, the one after the read.
        int line = 1 + (int) lost.path().stream().filter(p -> p.what().startsWith("reads ScriptTest.balance")).findFirst().orElseThrow().where().line();
        assertEquals("90", Determino.run(ScriptTest::twoPay, "Ann to ScriptTest.java:" + line, "Bob to end", "Ann to end").outcome());
        assertEquals("80", Determino.run(ScriptTest::twoPay, "Bob to " + WRITE, "Ann to end", "Bob to end").outcome());
    }

    @Test
    void fromAMomentOfAnotherRun() {
        Run run = Determino.run(ScriptTest::twoPay, "Ann to " + WRITE);
        int at = 0;
        while (!run.at(at).choices().stream().anyMatch(c -> c.startsWith("Ann: writes ScriptTest.balance"))) {
            at++;
        }
        assertEquals("90", run.at(at).fork("Bob to end", "Ann to end").outcome());
    }

    @Test
    void whatCantBeFollowedSaysWhy() {
        String m = assertThrows(IllegalStateException.class, () -> Determino.run(ScriptTest::twoPayUnderALock, "Ann to " + WRITE, "Bob to end")).getMessage();
        assertTrue(m.contains("\"Bob to end\"") && m.contains("Bob can't go on and waits for monitor"), m);
        m = assertThrows(IllegalStateException.class, () -> Determino.run(ScriptTest::twoPay, "Ann to ScriptTest.java:1")).getMessage();
        assertTrue(m.contains("Ann has ended") && m.contains("ScriptTest.java:"), m);
        m = assertThrows(IllegalStateException.class, () -> Determino.run(ScriptTest::twoPay, "Carol to end", "Ann to end")).getMessage();
        assertTrue(m.contains("there was no thread Carol in the whole run, only main, "), m);
        assertThrows(IllegalArgumentException.class, () -> Determino.run(ScriptTest::twoPay, "Ann quickly"));
    }

    static int left = 100;

    static void take(int amount) {
        if (left >= amount) {
            Determino.mark("checked");
            left -= amount;
        }
    }

    static void takeUnmarked(int amount) {
        if (left >= amount) {
            left -= amount;
        }
    }

    static String twoTake(Runnable ann, Runnable bob) throws InterruptedException {
        Thread a = new Thread(ann, "Ann");
        Thread b = new Thread(bob, "Bob");
        a.start();
        b.start();
        a.join();
        b.join();
        return "" + left;
    }

    static String marked() throws InterruptedException {
        return twoTake(() -> take(80), () -> take(70));
    }

    static class Till {
        int balance = 100;
    }

    /** An object's field by its class: which object it is has no name that a script's writer could know. */
    @Test
    void aFieldOfAnObject() {
        Run lost = Determino.run(ScriptTest::twoPayTill, "Ann to the write of ScriptTest$Till.balance", "Bob to end", "Ann to end");
        assertEquals("50", lost.outcome());
        assertEquals("20", Determino.run(ScriptTest::twoPayTill).outcome());
        String it = lost.path().stream().filter(s -> s.who().equals("Ann") && s.what().startsWith("writes ")).map(s -> s.what().replaceAll("writes | = .*", "")).filter(w -> w.contains("Till@")).findFirst().orElseThrow();
        assertEquals(lost.line(), Determino.run(ScriptTest::twoPayTill, "Ann to the write of " + it, "Bob to end", "Ann to end").line());
        assertThrows(IllegalStateException.class, () -> Determino.run(ScriptTest::twoPayTill, "Ann to the write of ScriptTest$Till@1.balance"));
    }

    static int twoPayTill() throws InterruptedException {
        Till till = new Till();
        Thread ann = new Thread(() -> till.balance -= 50, "Ann");
        Thread bob = new Thread(() -> till.balance -= 30, "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        return till.balance;
    }

    static String unmarked() throws InterruptedException {
        return twoTake(() -> takeUnmarked(80), () -> takeUnmarked(70));
    }

    @Test
    void aPlaceByItsNameAMethodOrAnAccess() {
        Run both = Determino.run(ScriptTest::marked, "Ann to checked", "Bob to checked", "Ann to end");
        assertEquals("-50", both.outcome());
        assertEquals("-50", Determino.run(ScriptTest::marked, "Bob to checked", "Ann to checked", "Bob to end").outcome());
        assertEquals("20", Determino.run(ScriptTest::marked, "Bob to ScriptTest.take", "Ann to end").outcome());
        assertEquals("30", Determino.run(ScriptTest::marked, "Ann to ScriptTest.take", "Bob to end").outcome());
        assertEquals("30", Determino.run(ScriptTest::unmarked, "Ann to the write of ScriptTest.left", "Bob to the write of ScriptTest.left", "Ann to end").outcome());
        assertEquals("100", "" + both.at("checked").world().field(ScriptTest.class, "left"));
        assertThrows(IllegalArgumentException.class, () -> both.at("cheked"));
        String m = assertThrows(IllegalStateException.class, () -> Determino.run(ScriptTest::marked, "Ann to cheked")).getMessage();
        assertTrue(m.contains("passed the marks [checked]"), m);
    }

    /** Also not to the compiler's model, which forgets what it knows of the fields at every other call. */
    @Test
    void aMarkIsNothingToTheRun() {
        for (Platform p : new Platform[] {Platform.sequential(), Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2)}) {
            Search with = Determino.on(p).search(ScriptTest::marked, 1500);
            Search without = Determino.on(p).search(ScriptTest::unmarked, 1500);
            assertEquals(without.toString(), with.toString(), p.toString());
        }
    }
}
