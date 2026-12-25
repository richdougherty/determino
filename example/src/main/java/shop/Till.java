package shop;

/** A till that must never go below zero. With two customers at once it does. */
public class Till {
    private int balance;

    public Till(int balance) {
        this.balance = balance;
    }

    public boolean pay(int amount) {
        if (balance < amount) {
            return false;
        }
        balance -= amount;
        return true;
    }

    public int balance() {
        return balance;
    }
}
