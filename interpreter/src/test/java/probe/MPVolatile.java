package probe;

/** Message passing through a volatile flag: "1,0" must not be found on any platform. */
public class MPVolatile {
    static int data, r1, r2;
    static volatile int flag;

    public static Object run() throws InterruptedException {
        Thread a = new Thread(() -> {
            data = 1;
            flag = 1;
        });
        Thread b = new Thread(() -> {
            r1 = flag;
            r2 = data;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return r1 + "," + r2;
    }
}
