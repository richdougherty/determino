package shop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.Determino;
import nz.rd.determino.Run;
import nz.rd.determino.Search;
import org.junit.jupiter.api.Test;

/** The till with the fault. These tests pass since they expect it. */
class TillTest {
    static int twoCustomers() throws InterruptedException {
        Till till = new Till(100);
        Thread ann = new Thread(() -> till.pay(80), "Ann");
        Thread bob = new Thread(() -> till.pay(80), "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        return till.balance();
    }

    /** Both see 100. Then each takes 80 of what is there (-60), or both write what they made of the 100 they saw (20). */
    @Test
    void aSearchFindsIt() {
        Search search = Determino.search(TillTest::twoCustomers);
        assertEquals(Set.of("20", "-60"), search.outcomes());
        AssertionError failure = assertThrows(AssertionError.class, () -> search.assertAlways(balance -> !balance.startsWith("-")));
        System.out.println(failure.getMessage());
        assertTrue(failure.getMessage().contains("A value changed between a look and what was done after it"), failure.getMessage());
    }

    @Test
    void theSameRunEachTime() {
        Run run = Determino.run(TillTest::twoCustomers,
                "Ann to the write of Till.balance",
                "Bob to the write of Till.balance",
                "Ann to end",
                "Bob to end");
        assertEquals("20", run.outcome());
    }
}
