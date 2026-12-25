package shop;

/** The same till, one customer at a time. */
public class SafeTill extends Till {
    public SafeTill(int balance) {
        super(balance);
    }

    @Override
    public synchronized boolean pay(int amount) {
        return super.pay(amount);
    }

    @Override
    public synchronized int balance() {
        return super.balance();
    }
}
