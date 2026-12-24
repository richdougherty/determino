package examples;

public class HelloSleep {
    public static void main(String[] args) throws InterruptedException {
        long start = System.currentTimeMillis();
        System.out.println("Hello,");
        Thread.sleep(1000);
        System.out.println("world! (" + (System.currentTimeMillis() - start) + "ms later)");
    }
}
