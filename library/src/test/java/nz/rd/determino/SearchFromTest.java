package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.Test;

/** A search that begins at a moment of a run: the way there is fixed, and only what comes after is tried. */
class SearchFromTest {
    static class Till {
        int balance = 100;

        boolean pay(int amount) {
            if (balance < amount) {
                return false;
            }
            Determino.mark("checked");
            balance -= amount;
            return true;
        }
    }

    static int twoPay() throws InterruptedException {
        ReentrantLock warm = new ReentrantLock();
        Till till = new Till();
        Thread ann = new Thread(() -> { warm.lock(); warm.unlock(); till.pay(80); }, "Ann");
        Thread bob = new Thread(() -> { warm.lock(); warm.unlock(); till.pay(70); }, "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        return till.balance;
    }

    @Test
    void whatCanComeAfterAnnHasChecked() {
        Run run = Determino.run(SearchFromTest::twoPay, "Ann to checked", "Bob to SearchFromTest$Till.pay");
        Search s = run.at("checked").search(20_000);
        assertTrue(s.finished(), s.toString());
        assertEquals(Set.of("20", "-50", "30"), s.outcomes(), s.toString());
        assertTrue(s.toString().contains("began as the run that was given, up to its step "), s.toString());
        Run bad = s.run("-50");
        assertEquals("-50", bad.again().outcome());
        assertEquals("-50", Determino.again(SearchFromTest::twoPay, bad.line()).outcome());
    }

    /** Once Ann has paid, nothing can go wrong any more: a search from there says so, one from the start doesn't. */
    @Test
    void laterThereIsLess() {
        Search s = Determino.run(SearchFromTest::twoPay, "Ann to end", "Bob to SearchFromTest$Till.pay").at("checked").search(20_000, "Ann to end");
        assertEquals(Set.of("20"), s.outcomes(), s.toString());
    }

    /** From the first moment it is the search of the whole program. */
    @Test
    void fromTheStartItIsTheWholeSearch() {
        Run run = Determino.run(Adds::adds);
        assertEquals(Determino.search(Adds::adds, 20_000).outcomes(), run.at(0).search(20_000).outcomes());
    }

    static class Adds {
        static int adds() throws InterruptedException {
            Till till = new Till();
            Thread ann = new Thread(() -> till.balance++, "Ann");
            ann.start();
            till.balance++;
            ann.join();
            return till.balance;
        }
    }

    /** From every moment of a run: it is brought there, and the run's own outcome is among those found. */
    @Test
    void everyMomentCanBeComeTo() {
        for (Platform p : new Platform[] {Platform.sequential(), Platform.hotspot(Platform.Arch.X86_64, Platform.Tier.C2), Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2)}) {
            Run run = Determino.on(p).run(Adds::adds);
            for (int i = 0; i < run.steps(); i++) {
                Search s = run.at(i).search(2_000);
                assertTrue(s.outcomes().contains(run.outcome()), p + " from " + i + "\n" + s);
            }
        }
    }

    static int shared;

    static int readsShared() throws InterruptedException {
        shared = 1;
        Thread ann = new Thread(() -> Determino.mark("before"), "Ann");
        ann.start();
        ann.join();
        return shared;
    }

    /** What if there had been more in the till, or less, when Ann had checked? */
    @Test
    void fromAMomentThatWasChanged() {
        Moment m = Determino.run(SearchFromTest::readsShared).at("before");
        assertEquals(Set.of("10"), m.put(SearchFromTest.class, "shared", 10).search(100).outcomes());
        assertEquals(Set.of("1"), m.search(100).outcomes());

        Setup sequential = Determino.on(Platform.sequential());
        Search s = sequential.run(SearchFromTest::twoPayFromOne, "Ann to checked", "Bob to SearchFromTest$Till.pay").at("checked").put(SearchFromTest.class, "one.balance", 1000).search(20_000);
        assertTrue(s.finished(), s.toString());
        assertEquals(Set.of("850", "920", "930"), s.outcomes(), s.toString());
        assertTrue(s.toString().contains(", where SearchFromTest.one.balance was set to 1000"), s.toString());
        canBeMadeAgain(s, SearchFromTest::twoPayFromOne);
        assertEquals(sequential.search(SearchFromTest::twoPayFromOne, 20_000).outcomes(), s.run("850").at(0).search(20_000).outcomes(), "at the start nothing was changed yet");
    }

    private static void canBeMadeAgain(Search s, Program p) {
        for (String o : s.outcomes()) {
            Run found = s.run(o);
            assertEquals(o, found.outcome());
            assertEquals(o, found.again().outcome());
            assertEquals(o, Determino.again(p, found.line()).outcome());
            assertEquals(Set.of(o), found.at(found.steps()).search(10).outcomes()); // changed long ago
        }
    }

    /** On AArch64 a load may have been done before the mark that comes before it: that one has the old value, as with {@link Moment#fork}. */
    @Test
    void whatWasReadAheadStaysAsItWas() {
        Search s = Determino.on(Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2)).run(SearchFromTest::readsShared).at("before").put(SearchFromTest.class, "shared", 10).search(1_000);
        assertTrue(s.finished() && s.outcomes().contains("10"), s.toString());
        canBeMadeAgain(s, SearchFromTest::readsShared);
    }

    static Till one;

    static int twoPayFromOne() throws InterruptedException {
        one = new Till();
        Thread ann = new Thread(() -> one.pay(80), "Ann"), bob = new Thread(() -> one.pay(70), "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        return one.balance;
    }

    static int flag;

    static int clears() throws InterruptedException {
        int[] saw = new int[1];
        Thread ann = new Thread(() -> {
            while (flag == 1) {
                flag = 0;
            }
        }, "Ann");
        Thread bob = new Thread(() -> saw[0] = flag, "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        return saw[0];
    }

    /** Ann herself takes the change back, and all is as it was before the change: how it goes on from there hasn't been tried yet. */
    @Test
    void theStateBeforeTheChangeIsNotTakenForTried() {
        Run run = Determino.on(Platform.sequential()).run(SearchFromTest::clears, "Ann to the read of SearchFromTest.flag", "Bob to the read of SearchFromTest.flag", "main 1");
        int there = run.path().stream().filter(s -> s.what().startsWith("reads SearchFromTest.flag")).findFirst().orElseThrow().number();
        Search s = run.at(there).put(SearchFromTest.class, "flag", 1).search(100);
        assertEquals(Set.of("0", "1"), s.outcomes(), s.toString());
    }
}
