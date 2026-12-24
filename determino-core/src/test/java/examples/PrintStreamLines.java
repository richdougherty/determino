package examples;

/** Two threads printing lines: each println is atomic, even with preemption inside PrintStream. */
public class PrintStreamLines {
    public static void main(String[] args) throws InterruptedException {
        Thread a = new Thread(() -> {
            for (int i = 0; i < 3; i++) {
                System.out.println("aaaaaaaa" + i);
            }
        });
        Thread b = new Thread(() -> {
            for (int i = 0; i < 3; i++) {
                System.out.println("bbbbbbbb" + i);
            }
        });
        a.start();
        b.start();
        a.join();
        b.join();
    }
}
