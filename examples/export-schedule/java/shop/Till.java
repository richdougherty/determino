package shop;

/** Two clerks sell at one till. Reading the balance and writing it back are two steps, so one sale can overwrite the other. */
public class Till {
    static int balance;

    static void sell(int price) {
        int before = balance;
        balance = before + price;
    }

    public static void main(String[] args) throws InterruptedException {
        Thread ann = new Thread(() -> sell(10), "ann");
        Thread bob = new Thread(() -> sell(5), "bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        System.out.println("balance " + balance);
    }
}
