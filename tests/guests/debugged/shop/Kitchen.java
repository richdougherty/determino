package shop;

/** One thread writes an order down and rings a bell. The other hears the bell and reads the order. Neither locks. */
public class Kitchen {
    int plates;
    boolean bell;

    void order() {
        plates = 12;
        bell = true;
    }

    void cook() {
        boolean rang = bell;
        int seen = plates;
        System.out.println(rang ? "cooks " + seen : "no order yet");
    }

    public static void main(String[] args) throws InterruptedException {
        Kitchen kitchen = new Kitchen();
        Thread waiter = new Thread(kitchen::order, "waiter");
        Thread cook = new Thread(kitchen::cook, "cook");
        waiter.start();
        cook.start();
        waiter.join();
        cook.join();
    }
}
