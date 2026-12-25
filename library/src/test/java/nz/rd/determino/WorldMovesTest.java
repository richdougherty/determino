package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/** The world moves too: time, the power, a disk. By a script, by a search, and by both. */
class WorldMovesTest {
    /** A lock that is given for ten seconds: who holds it past that shares it with the next. */
    static class Lease {
        private long until;

        synchronized boolean take() {
            if (System.nanoTime() < until) {
                return false;
            }
            until = System.nanoTime() + 10_000_000_000L;
            return true;
        }
    }

    static volatile int inside, most;

    private static void write() {
        Determino.mark("took it");
        int now = ++inside;
        most = Math.max(most, now);
        inside--;
    }

    /** Ann takes the lease and writes; Bob tries, waits until it must have ended, and tries again. */
    static String lease() throws InterruptedException {
        Lease lease = new Lease();
        Thread ann = new Thread(() -> {
            if (lease.take()) {
                write();
            }
        }, "Ann");
        Thread bob = new Thread(() -> {
            try {
                if (!lease.take()) {
                    Thread.sleep(11_000);
                    lease.take();
                }
                write();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }, "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        return "most inside " + most;
    }

    static final Object WORD = new Object();
    static boolean given;

    /** Bob takes the word as soon as he has woken: he asks if it was given, and doesn't ask again. */
    static String waitsUnderAnIf() throws InterruptedException {
        given = false;
        String[] saw = new String[1];
        Thread bob = new Thread(() -> {
            synchronized (WORD) {
                if (!given) {
                    try {
                        WORD.wait();
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                }
                saw[0] = given ? "given" : "not given";
            }
        }, "Bob");
        bob.start();
        synchronized (WORD) {
            given = true;
            WORD.notify();
        }
        bob.join();
        return saw[0];
    }

    /** What may happen besides is named in the answer, and with it switched on the fault is found; or told by a script. */
    @Test
    void aWaitThatEndsForNoReason() {
        Search usual = calm().search(WorldMovesTest::waitsUnderAnIf, 2000), wakes = calm().with("wakes").search(WorldMovesTest::waitsUnderAnIf, 2000);
        assertEquals(Set.of("given"), usual.outcomes());
        assertTrue(usual.finished() && usual.leftOut().contains("a thread that wakes from a wait or a park for no reason (wakes)"), usual.toString());
        assertEquals(Set.of("given", "not given"), wakes.outcomes());
        assertFalse(wakes.leftOut().toString().contains("(wakes)"));
        assertEquals("not given", calm().with("wakes").run(WorldMovesTest::waitsUnderAnIf, "Bob wakes for no reason", "Bob to end").outcome());
    }

    private static final String LATER = "timeouts";

    private static Setup calm() {
        return Determino.on(Platform.sequential());
    }

    /** Ann is held up while she has it, for longer than it lasts. The story told exactly. */
    @Test
    void aHolderWhoIsHeldUpByScript() {
        String[] story = {"Ann to the write of WorldMovesTest.most", "time passes", "Bob to the write of WorldMovesTest.most", "Ann to end"};
        Run run = calm().with(LATER).run(WorldMovesTest::lease, story);
        assertEquals("most inside 2", run.outcome());
        assertEquals("most inside 2", run.again().outcome());
        assertTrue(run.told().contains("the clock ends the timed wait of Bob"), run.told());
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> calm().run(WorldMovesTest::lease, story));
        assertTrue(e.getMessage().contains("time passes") && e.getMessage().contains("with(...)"), e.getMessage());
    }

    /** The story up to where it matters, and a search for the rest: it finds that both can be inside, and that they need not be. */
    @Test
    void aScriptAndThenASearch() {
        Search s = calm().with(LATER).script("Ann to took it", "time passes").search(WorldMovesTest::lease, 20_000);
        assertEquals(Set.of("most inside 1", "most inside 2"), s.outcomes(), s.toString());
        assertTrue(s.finished() && s.toString().contains("that was left open") && s.toString().contains("Every run followed the script \"Ann to took it\", \"time passes\""), s.toString());
        Run both = s.run("most inside 2");
        assertEquals("most inside 2", both.again().outcome());
        assertEquals("most inside 2", Determino.again(WorldMovesTest::lease, both.text()).outcome());
    }

    /** What happens when something is seen, and not after so many steps. */
    @Test
    void whenSomethingIsSeen() {
        Search s = calm().with(LATER).script("when Ann passes took it", "time passes").search(WorldMovesTest::lease, 300);
        assertTrue(s.outcomes().contains("most inside 2") && s.toString().contains("could not, and were given up"), s.toString()); // where Bob had it first, he waits for no time
        assertThrows(IllegalStateException.class, () -> calm().with(LATER).script("when Ann passes something else", "time passes").search(WorldMovesTest::lease, 20));
        assertThrows(IllegalStateException.class, () -> calm().run(WorldMovesTest::lease, "when Ann passes something else"));
    }

    static String saves() throws java.io.IOException {
        Path file = Path.of("/tmp/kept.txt");
        Files.writeString(file, "one");
        System.out.println("saved");
        Files.writeString(file, "two");
        return "up";
    }

    static String recover() throws java.io.IOException {
        Path file = Path.of("/tmp/kept.txt");
        return Files.exists(file) ? "found " + Files.readString(file) : "nothing";
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "the program's files and sockets aren't modelled on Windows yet")
    void thePowerFailsWhenALineWasPrinted() {
        Run run = calm().with("crash").run(WorldMovesTest::saves, "when it has printed saved", "the power fails");
        assertTrue(run.outcome().startsWith("crashed: "), run.outcome());
        assertEquals(run.outcome(), run.again().outcome());
        Search s = calm().with("crash").script("when it has printed saved", "the power fails").search(WorldMovesTest::saves, 1000);
        assertTrue(s.finished(), s.toString());
        assertTrue(s.outcomes().stream().allMatch(o -> o.startsWith("crashed: ")), s.toString());
        assertFalse(s.outcomes().isEmpty());
    }

    @Test
    void wordsThatAreNoPartOfAScript() {
        for (String s : new String[] {"when the moon is full", "time flies", "Ann"}) {
            assertTrue(assertThrows(IllegalArgumentException.class, () -> calm().run(WorldMovesTest::lease, s)).getMessage().contains("no part of a script"), s);
        }
    }
}
