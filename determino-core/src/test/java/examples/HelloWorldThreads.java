package examples;

/** Two threads race to print. Which goes first is up to the scheduler. */
public class HelloWorldThreads {
    public static void main(String[] args) throws InterruptedException {
        Thread hello = new Thread(() -> System.out.println("hello"));
        Thread world = new Thread(() -> System.out.println("world"));
        hello.start();
        world.start();
        hello.join();
        world.join();
    }
}
