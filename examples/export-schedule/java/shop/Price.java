package shop;

/** A cache that keeps an old price: the reader puts in what it read before the price changed, after the change has emptied the cache. */
public class Price {
    static volatile int stored = 10;
    static volatile Integer cached;

    static int read() {
        Integer price = cached;
        if (price == null) {
            price = stored;
            cached = price;
        }
        return price;
    }

    static void change(int price) {
        stored = price;
        cached = null;
    }

    public static void main(String[] args) throws InterruptedException {
        Thread reader = new Thread(Price::read, "reader");
        reader.start();
        change(12);
        reader.join();
        System.out.println("price " + read());
    }
}
