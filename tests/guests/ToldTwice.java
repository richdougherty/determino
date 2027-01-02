/** What was stored before a flag: a race if the flag's first value is seen, and none with either of the others. */
public class ToldTwice {
    static int data;
    static volatile int flag;

    public static void main(String[] args) throws Exception {
        int[] saw = new int[1];
        Thread tells = new Thread(() -> {
            data = 1;
            flag = 1;
            flag = 2;
        });
        Thread asks = new Thread(() -> {
            saw[0] = flag;
            int of = data;
        });
        tells.start();
        asks.start();
        tells.join();
        asks.join();
        System.out.println(saw[0]);
    }
}
