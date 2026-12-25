package probe;

/** Message passing, plain fields: "1,0" (the flag seen, the data not) needs the writer's stores or the reader's reads out of order. */
public class MP {
    static int data, flag, r1, r2;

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
