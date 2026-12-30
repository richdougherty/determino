public class Till {
    static int balance = 100;

    static void pay(int amount) {
        if (balance >= amount) {
            balance -= amount;
        }
    }

    public static void main(String[] args) throws InterruptedException {
        Thread ann = new Thread(() -> pay(80), "Ann");
        Thread bob = new Thread(() -> pay(80), "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        System.out.println("left: " + balance);
    }
}
