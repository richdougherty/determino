package shop;

import nz.rd.determino.Determino;
import org.junit.jupiter.api.Test;

class SafeTillTest {
    static int twoCustomers() throws InterruptedException {
        Till till = new SafeTill(100);
        Thread ann = new Thread(() -> till.pay(80), "Ann");
        Thread bob = new Thread(() -> till.pay(80), "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        return till.balance();
    }

    @Test
    void neverBelowZero() {
        Determino.search(SafeTillTest::twoCustomers).assertAlways(balance -> !balance.startsWith("-"));
    }
}
