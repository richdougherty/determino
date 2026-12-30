import java.util.concurrent.CountDownLatch;

/** A shop whose clerk checks the stock, then writes the sale down, in two steps; a second clerk sells the last one in between when the first
  * is late at `record`. And two kinds of customers, so that a stop can ask which one a clerk serves.
  * With an argument, the second clerk sells nothing, but asks without a pause until the first one's sale is written down. */
class Delays {
    static int stock = 1;
    static int sold;

    static synchronized boolean inStock() { return stock > 0; }
    static synchronized void record(String customer) { stock--; sold++; }

    static void serve(String customer) {
        if (inStock()) {
            record(customer);
        }
    }

    public static void main(String[] args) throws Exception {
        Thread ann = new Thread(() -> serve("ann's customer"), "ann");
        Thread bob = new Thread(() -> serve("bob's customer"), "bob");
        ann.start(); ann.join();
        stock = 1; sold = 0;
        ann = new Thread(() -> serve("ann's second"), "ann");
        if (args.length > 0) {
            bob = new Thread(() -> { while (inStock()) { } }, "bob");
        }
        ann.start(); bob.start();
        ann.join(); bob.join();
        System.out.println("sold " + sold + ", stock " + stock);
    }
}
