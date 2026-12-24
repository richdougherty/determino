package examples;

public class ThreadNames {
    public static void main(String[] args) throws InterruptedException {
        Runnable report = () -> System.out.println(Thread.currentThread().getName());
        report.run();
        Thread a = new Thread(report);
        a.start();
        a.join();
        Thread b = new Thread(report, "custom");
        b.start();
        b.join();
        Thread c = new Thread(report);
        c.start();
        c.join();
        System.out.println("alive after join: " + c.isAlive());
    }
}
