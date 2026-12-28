package shop;

import java.util.ArrayList;
import java.util.List;

/** Two threads pay into one till, and nobody locks it. */
public class Till {
    static int opened;
    private final List<String> names = new ArrayList<>();
    private long balance;
    private int[] coins = {1, 2, 5};

    void pay(String who, int amount) {
        long before = balance;
        balance = before + amount;

        names.add(who);
    }

    static void refuses(int amount) {
        try {
            if (amount < 0) throw new IllegalArgumentException("negative: " + amount);
        } catch (IllegalArgumentException e) {
            System.out.println(e.getMessage());
        }
    }

    public static void main(String[] args) throws InterruptedException {
        opened++;
        Till till = new Till();
        for (int i = 0; i < 3; i++) {
            till.pay("main", i);
        }
        Thread other = new Thread(() -> till.pay("other", 10), "other");
        other.start();
        till.pay("main", 100);
        other.join();
        refuses(-1);
        System.out.println(till.balance);
        throw new IllegalStateException("closed");
    }
}
