package examples;

/** One thread calls {@code add} three times; another reads what it has added so far. */
public class Calls {
    static int added;
    static int seen = -1;

    static void add() {
        added++;
    }

    public static String main() throws InterruptedException {
        added = 0;
        seen = -1;
        Thread adder = new Thread(() -> {
            add();
            add();
            add();
        }, "adder");
        Thread reader = new Thread(() -> seen = added, "reader");
        adder.start();
        reader.start();
        adder.join();
        reader.join();
        return "seen " + seen;
    }
}
